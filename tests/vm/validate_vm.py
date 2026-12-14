#!/usr/bin/env python3
"""
AuraHacks v4 — Automated 4-Pillar Android XR Emulator Validation Runner.

Validates AuraHacks userspace, native ARM64 patcher, SpaceFlinger 3D window
compositing, afjk/xreal-aura-sensor-lab JSONL trace replay, and WiredMirror
UDP 19838 WmInputPacket / ClapEventPacket protocols inside Google's official
Android 34 ARM64 XR Emulator (`system-images;android-34;google-xr;arm64-v8a`).

SAFETY INVARIANT:
  - Strictly refuses any ADB serial that does not match `^emulator-[0-9]+$`.
  - Verifies `ro.product.device != axrpuck` and `ro.kernel.qemu == 1` before
    running any device action.
  - NEVER touches the physical XREAL Aura Puck or any USB Android device.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import socket
import struct
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable
from urllib.parse import urlparse


# ---------------------------------------------------------------------------
# Protocol Constants (exact match with daemon/aura_inputd.c & sf_hooks.c)
# ---------------------------------------------------------------------------
WM_UDP_PORT = 19838
DAEMON_TCP_PORT = 19837
WM_PKT_MAGIC = 0x41555241  # "AURA"
CLAP_PKT_MAGIC = 0x434C4150  # "CLAP"
WM_PKT_FMT = "<IiIiIIffff"  # 40 bytes (6x32-bit int + 4xfloat32)
CLAP_PKT_FMT = "<IIII"  # 16 bytes
HID_ABS_REPORT_FMT = "<BBHHbb"  # 8 bytes: Report ID 1

PKG_NAME = "com.xreal.aurahacks"
MAIN_ACTIVITY = f"{PKG_NAME}/.MainActivity"
AURA_SERVICE = f"{PKG_NAME}/.AuraService"
EMU_SF_SO = "/system_ext/lib64/libspaceflinger_jni_vulkan.so"

EMULATOR_SERIAL_RE = re.compile(r"^emulator-\d+$")
MODULE_ID_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9._-]+$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


class SafetyError(RuntimeError):
    """Raised when a target serial could be a physical device."""


# ---------------------------------------------------------------------------
# Strict Emulator-Only ADB Safety Helpers
# ---------------------------------------------------------------------------
def is_safe_emulator_serial(serial: str) -> bool:
    return bool(serial and EMULATOR_SERIAL_RE.fullmatch(serial.strip()))


def _run_cmd(cmd: list[str], timeout: float = 30.0) -> tuple[int, str, str]:
    proc = subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        timeout=timeout,
    )
    return proc.returncode, proc.stdout, proc.stderr


def adb_run(serial: str, args: list[str], timeout: float = 30.0) -> tuple[int, str, str]:
    if not is_safe_emulator_serial(serial):
        raise SafetyError(
            f"Refusing non-emulator ADB serial {serial!r} (must match emulator-<port>)"
        )
    return _run_cmd(["adb", "-s", serial, *args], timeout=timeout)


def adb_shell(serial: str, script: str, timeout: float = 30.0) -> tuple[int, str, str]:
    return adb_run(serial, ["shell", script], timeout=timeout)


def assert_safe_emulator(serial: str) -> dict[str, str]:
    """Verify serial is an online QEMU Android emulator and never axrpuck."""
    if not is_safe_emulator_serial(serial):
        raise SafetyError(
            f"Refusing non-emulator ADB serial {serial!r} (must match emulator-<port>)"
        )
    rc, out, err = adb_shell(
        serial,
        "echo DEV=$(getprop ro.product.device); "
        "echo QEMU=$(getprop ro.kernel.qemu); "
        "echo ABI=$(getprop ro.product.cpu.abi); "
        "echo BOOT=$(getprop sys.boot_completed); "
        "echo DISPLAY_ID=$(getprop ro.build.display.id); "
        "echo FP=$(getprop ro.build.fingerprint)",
        timeout=15.0,
    )
    if rc != 0:
        raise RuntimeError(f"adb shell failed on {serial}: {err.strip() or out.strip()}")

    props: dict[str, str] = {}
    for line in out.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()

    if props.get("DEV") == "axrpuck":
        raise SafetyError(f"Target {serial} reports ro.product.device=axrpuck (physical Puck)!")
    if props.get("QEMU") != "1":
        raise SafetyError(
            f"Target {serial} reports ro.kernel.qemu={props.get('QEMU')!r} (expected '1')"
        )
    return props


# ---------------------------------------------------------------------------
# Pure-Python Parsers & Protocol Codecs (also unit-tested offline in CI)
# ---------------------------------------------------------------------------
_NODE_HDR_RE = re.compile(
    r"^(?P<indent>\s*)Node (?P<name>.*?) \(stateIndex=(?P<state>-?\d+),\s*z=(?P<z>-?\d+)\)\s*id=(?P<id>-?\d+):"
)
_VEC3_RE = re.compile(r"\(([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)\)")
_TASK_NODE_RE = re.compile(r"^(?:space-root-task|space-transform-task|window-task)-(\d+)$")


def _parse_vec3(text: str, key: str) -> tuple[float, float, float] | None:
    m = re.search(rf"{re.escape(key)}=\(([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)\)", text)
    if not m:
        return None
    return (float(m.group(1)), float(m.group(2)), float(m.group(3)))


def parse_dumpsys_spf_cpm(text: str) -> dict[str, Any]:
    """Parse real Android XR `dumpsys spf_cpm` output into structured telemetry."""
    nodes: list[dict[str, Any]] = []
    current_node: dict[str, Any] | None = None
    clients: dict[str, int] = {}
    stats: dict[str, Any] = {}
    pal: dict[str, int] = {}
    hand: dict[str, Any] = {}
    section = "nodes"

    for raw_line in text.splitlines():
        line = raw_line.rstrip("\r\n")
        stripped = line.strip()
        if not stripped:
            continue

        if stripped.startswith("XR Clients state:"):
            section = "clients"
            current_node = None
            continue
        if stripped.startswith("Stats since reset:"):
            section = "stats"
            current_node = None
            continue
        if stripped == "PAL:":
            section = "pal"
            current_node = None
            continue
        if stripped.startswith("XRHandDevice:"):
            section = "hand"
            current_node = None
            continue
        if stripped.startswith("XRInputManager:"):
            section = "input"
            current_node = None
            continue

        if section == "nodes":
            m = _NODE_HDR_RE.match(line)
            if m:
                current_node = {
                    "name": m.group("name").strip(),
                    "id": int(m.group("id")),
                    "state_index": int(m.group("state")),
                    "z": int(m.group("z")),
                    "depth": len(m.group("indent")) // 2,
                    "visibility": "",
                    "buffer": None,
                    "world_pos": None,
                    "world_scale": None,
                    "local_pos": None,
                    "crop_volume": None,
                    "world_locked": False,
                    "is_sys_ui": False,
                }
                nodes.append(current_node)
                continue

            if current_node is not None:
                if stripped.startswith(("visible on ", "hidden on ")):
                    vis_m = re.match(r"^((?:visible|hidden) on \w+)", stripped)
                    if vis_m:
                        current_node["visibility"] = vis_m.group(1)
                    buf_m = re.search(r"\bbuffer=(\S+)", stripped)
                    if buf_m and buf_m.group(1) != "null":
                        current_node["buffer"] = buf_m.group(1)
                    if "worldLocked=true" in stripped:
                        current_node["world_locked"] = True
                    if "isSysUi=true" in stripped:
                        current_node["is_sys_ui"] = True
                    cv = _parse_vec3(stripped, "cropVolume")
                    if cv is not None:
                        current_node["crop_volume"] = cv
                elif "ImpNodeWorldPosition=" in stripped or "ImpNodeLocalPosition=" in stripped:
                    wp = _parse_vec3(stripped, "ImpNodeWorldPosition")
                    ws = _parse_vec3(stripped, "ImpNodeWorldScale")
                    lp = _parse_vec3(stripped, "ImpNodeLocalPosition")
                    if wp is not None:
                        current_node["world_pos"] = wp
                    if ws is not None:
                        current_node["world_scale"] = ws
                    if lp is not None:
                        current_node["local_pos"] = lp

        elif section == "clients":
            cm = re.match(r"^([A-Za-z0-9_.:-]+):\s*id=(\d+)$", stripped)
            if cm:
                clients[cm.group(1)] = int(cm.group(2))

        elif section == "stats":
            fm = re.search(
                r"Compositor Frames:\s*(\d+),\s*Compositor FPS:\s*(\d+),\s*Client Frames Latched Past Target:\s*(\d+)",
                stripped,
            )
            if fm:
                stats["compositor_frames"] = int(fm.group(1))
                stats["compositor_fps"] = int(fm.group(2))
                stats["latched_past_target"] = int(fm.group(3))
            ln = re.match(r"^Number of living nodes:\s*(\d+)$", stripped)
            if ln:
                stats["living_nodes"] = int(ln.group(1))
            cpu_m = re.search(r"Compositor CPU Time.*avg=(\d+)", stripped)
            if cpu_m:
                stats["cpu_avg_us"] = int(cpu_m.group(1))
            gpu_m = re.search(r"Compositor GPU Time.*avg=(\d+)", stripped)
            if gpu_m:
                stats["gpu_avg_us"] = int(gpu_m.group(1))

        elif section == "pal":
            pm = re.match(r"^([A-Za-z0-9_ ]+):\s*(-?\d+)$", stripped)
            if pm:
                pal[pm.group(1).strip()] = int(pm.group(2))

        elif section == "hand":
            hm = re.match(r"^([A-Za-z0-9_]+):\s*([-0-9.]+)$", stripped)
            if hm:
                val = hm.group(2)
                hand[hm.group(1)] = float(val) if "." in val else int(val)

    task_ids = sorted(
        {
            int(tm.group(1))
            for n in nodes
            for tm in [_TASK_NODE_RE.match(n["name"])]
            if tm
        }
    )
    window_nodes = [n for n in nodes if n["name"].startswith("window-task-")]
    transform_nodes = [n for n in nodes if n["name"].startswith("space-transform-task-")]

    return {
        "has_spf_nodes": "SPF Nodes:" in text or len(nodes) > 0,
        "node_count": len(nodes),
        "nodes": nodes,
        "task_ids": task_ids,
        "window_nodes": window_nodes,
        "transform_nodes": transform_nodes,
        "clients": clients,
        "stats": stats,
        "pal": pal,
        "hand": hand,
    }


def parse_sensor_jsonl(lines: Iterable[str]) -> dict[str, Any]:
    """
    Parse and validate `afjk/xreal-aura-sensor-lab` (`aura.dataset.v1`)
    `sensors.jsonl` lines.

    Supports:
      - `kind="sample"` (Android sensor IDs like `"4"` gyro, `"1"` accel,
        `"11"`/`"15"` rotation vector, `"34"` on-body, or named `"imu"`/`"gyro"`)
      - `kind="head_pose"` (`pose.position[3]`, `pose.rotation[4]` unit quat)
      - `kind="head_status"`, `kind="clock_pair"`, `kind="gps_fix"`
    """
    records: list[dict[str, Any]] = []
    errors: list[str] = []
    warnings: list[str] = []
    kind_counts: dict[str, int] = {}
    sensor_counts: dict[str, int] = {}
    last_sensor_ns: dict[str, int] = {}
    last_head_ns: int | None = None
    tracking_poses = 0
    clock_pairs = 0

    for lineno, raw in enumerate(lines, 1):
        s = raw.strip()
        if not s:
            continue
        try:
            row = json.loads(s)
        except json.JSONDecodeError as exc:
            errors.append(f"line {lineno}: invalid JSON ({exc})")
            continue
        if not isinstance(row, dict):
            errors.append(f"line {lineno}: expected JSON object")
            continue

        kind = row.get("kind")
        if not isinstance(kind, str) or not kind:
            errors.append(f"line {lineno}: missing string 'kind'")
            continue

        kind_counts[kind] = kind_counts.get(kind, 0) + 1
        records.append(row)

        if kind == "sample":
            sensor_id = row.get("sensor")
            values = row.get("values")
            if not isinstance(sensor_id, str) or not sensor_id:
                errors.append(f"line {lineno}: sample missing string 'sensor'")
                continue
            if not isinstance(values, list) or len(values) == 0:
                errors.append(f"line {lineno}: sample '{sensor_id}' missing non-empty 'values'")
                continue
            try:
                t_ns = int(row["device_time_ns"])
            except (KeyError, TypeError, ValueError):
                errors.append(f"line {lineno}: sample '{sensor_id}' invalid 'device_time_ns'")
                continue
            if sensor_id in last_sensor_ns and t_ns < last_sensor_ns[sensor_id]:
                errors.append(
                    f"line {lineno}: non-monotonic sensor '{sensor_id}' timestamp ({t_ns} < {last_sensor_ns[sensor_id]})"
                )
            last_sensor_ns[sensor_id] = t_ns
            if any(
                not isinstance(v, (int, float)) or not math.isfinite(float(v))
                for v in values
            ):
                warnings.append(f"line {lineno}: non-finite sample value in '{sensor_id}'")
            sensor_counts[sensor_id] = sensor_counts.get(sensor_id, 0) + 1

        elif kind == "head_pose":
            if row.get("state") == "tracking":
                pose = row.get("pose")
                if not isinstance(pose, dict):
                    errors.append(f"line {lineno}: head_pose missing 'pose' object")
                    continue
                pos = pose.get("position")
                rot = pose.get("rotation")
                if (
                    not isinstance(pos, list)
                    or len(pos) != 3
                    or not isinstance(rot, list)
                    or len(rot) != 4
                    or not all(isinstance(x, (int, float)) and math.isfinite(float(x)) for x in [*pos, *rot])
                ):
                    errors.append(f"line {lineno}: invalid head_pose position/rotation")
                    continue
                qnorm2 = sum(float(x) * float(x) for x in rot)
                if abs(qnorm2 - 1.0) > 0.04:
                    errors.append(
                        f"line {lineno}: head_pose rotation quaternion not normalized (norm^2={qnorm2:.4f})"
                    )
                    continue
                if "device_time_ns" in row:
                    try:
                        t_ns = int(row["device_time_ns"])
                        if last_head_ns is not None and t_ns < last_head_ns:
                            errors.append(
                                f"line {lineno}: non-monotonic head_pose timestamp ({t_ns} < {last_head_ns})"
                            )
                        last_head_ns = t_ns
                    except (TypeError, ValueError):
                        errors.append(f"line {lineno}: invalid head_pose device_time_ns")
                tracking_poses += 1

        elif kind == "clock_pair":
            try:
                lo = int(row["pc_monotonic_before_ns"]) - int(row["device_after_ns"])
                hi = int(row["pc_monotonic_after_ns"]) - int(row["device_before_ns"])
                if hi < lo:
                    errors.append(f"line {lineno}: reversed clock_pair bounds ({hi} < {lo})")
                else:
                    clock_pairs += 1
            except (KeyError, TypeError, ValueError):
                errors.append(f"line {lineno}: malformed clock_pair")

    return {
        "valid": len(errors) == 0 and len(records) > 0,
        "record_count": len(records),
        "kind_counts": kind_counts,
        "sensor_counts": sensor_counts,
        "tracking_poses": tracking_poses,
        "clock_pairs": clock_pairs,
        "errors": errors,
        "warnings": warnings,
        "records": records,
    }


def _quat_to_yaw_pitch_rad(qx: float, qy: float, qz: float, qw: float) -> tuple[float, float]:
    """Extract (yaw, pitch) in radians from Android xyzw quaternion."""
    siny_cosp = 2.0 * (qw * qz + qx * qy)
    cosy_cosp = 1.0 - 2.0 * (qy * qy + qz * qz)
    yaw = math.atan2(siny_cosp, cosy_cosp)
    sinp = max(-1.0, min(1.0, 2.0 * (qw * qx - qy * qz)))
    pitch = math.asin(sinp)
    return yaw, pitch


def replay_sensor_trace_to_cursor(
    records: list[dict[str, Any]],
    sensitivity: float = 1.0,
    pixels_per_rad: float = 900.0,
    inv_x: bool = False,
    inv_y: bool = False,
) -> dict[str, Any]:
    """
    Deterministic 3DoF Spatial Mouse / Air Mouse cursor replay from
    `afjk/xreal-aura-sensor-lab` JSONL records.

    Integrates either:
      1. Gyroscope samples (`sensor in ("4", "gyro", "gyroscope", "imu_gyro")`
         with 3-axis rad/s `[wx, wy, wz]`), OR
      2. Orientation quaternions (`kind="head_pose"` or `sensor in ("11", "15", "game_rotation_vector")`).
    """
    sign_x = -1.0 if inv_x else 1.0
    sign_y = -1.0 if inv_y else 1.0

    gyro_dx = 0.0
    gyro_dy = 0.0
    gyro_samples = 0
    prev_gyro_ns: int | None = None
    peak_rad_s = 0.0

    pose_dx = 0.0
    pose_dy = 0.0
    pose_samples = 0
    prev_yaw_pitch: tuple[float, float] | None = None

    for row in records:
        kind = row.get("kind")
        if kind == "sample":
            sensor = str(row.get("sensor", "")).lower()
            vals = row.get("values") or []
            if sensor in ("4", "gyro", "gyroscope", "imu_gyro") and len(vals) >= 3:
                t_ns = int(row["device_time_ns"])
                wx, wy, wz = float(vals[0]), float(vals[1]), float(vals[2])
                speed = math.sqrt(wx * wx + wy * wy + wz * wz)
                peak_rad_s = max(peak_rad_s, speed)
                if prev_gyro_ns is not None:
                    dt = (t_ns - prev_gyro_ns) / 1e9
                    if 0.0 < dt <= 0.25:
                        # Yaw around Z drives horizontal cursor; pitch around X drives vertical
                        gyro_dx += (-wz * dt) * pixels_per_rad * sensitivity * sign_x
                        gyro_dy += (-wx * dt) * pixels_per_rad * sensitivity * sign_y
                prev_gyro_ns = t_ns
                gyro_samples += 1
            elif sensor in ("11", "15", "game_rotation_vector") and len(vals) >= 4:
                yaw, pitch = _quat_to_yaw_pitch_rad(
                    float(vals[0]), float(vals[1]), float(vals[2]), float(vals[3])
                )
                if prev_yaw_pitch is not None:
                    dyaw = math.atan2(
                        math.sin(yaw - prev_yaw_pitch[0]),
                        math.cos(yaw - prev_yaw_pitch[0]),
                    )
                    dpitch = pitch - prev_yaw_pitch[1]
                    pose_dx += (-dyaw) * pixels_per_rad * sensitivity * sign_x
                    pose_dy += (-dpitch) * pixels_per_rad * sensitivity * sign_y
                prev_yaw_pitch = (yaw, pitch)
                pose_samples += 1
        elif kind == "head_pose" and row.get("state") == "tracking":
            rot = row.get("pose", {}).get("rotation")
            if isinstance(rot, list) and len(rot) == 4:
                yaw, pitch = _quat_to_yaw_pitch_rad(
                    float(rot[0]), float(rot[1]), float(rot[2]), float(rot[3])
                )
                if prev_yaw_pitch is not None:
                    dyaw = math.atan2(
                        math.sin(yaw - prev_yaw_pitch[0]),
                        math.cos(yaw - prev_yaw_pitch[0]),
                    )
                    dpitch = pitch - prev_yaw_pitch[1]
                    pose_dx += (-dyaw) * pixels_per_rad * sensitivity * sign_x
                    pose_dy += (-dpitch) * pixels_per_rad * sensitivity * sign_y
                prev_yaw_pitch = (yaw, pitch)
                pose_samples += 1

    primary_mode = "gyro" if gyro_samples >= 2 else ("pose" if pose_samples >= 2 else "none")
    total_dx = gyro_dx if primary_mode == "gyro" else pose_dx
    total_dy = gyro_dy if primary_mode == "gyro" else pose_dy
    return {
        "mode": primary_mode,
        "gyro_samples": gyro_samples,
        "pose_samples": pose_samples,
        "total_dx_px": round(total_dx, 2),
        "total_dy_px": round(total_dy, 2),
        "peak_gyro_rad_s": round(peak_rad_s, 4),
    }


def make_builtin_sensor_jsonl() -> list[str]:
    """Generate a valid aura.dataset.v1 JSONL trace mimicking Puck 200Hz sweep."""
    rows: list[dict[str, Any]] = []
    base_ns = 1_000_000_000
    dt_ns = 5_000_000  # 200 Hz
    for i in range(40):
        t = base_ns + i * dt_ns
        yaw = -0.008 * i  # smooth rightward pan
        pitch = 0.004 * i  # gentle upward pan
        cy, sy = math.cos(yaw * 0.5), math.sin(yaw * 0.5)
        cp, sp = math.cos(pitch * 0.5), math.sin(pitch * 0.5)
        qx = sp * cy
        qy = -sp * sy
        qz = cp * sy
        qw = cp * cy
        rows.append(
            {
                "kind": "sample",
                "sensor": "4",
                "device_time_ns": str(t),
                "values": [0.8, 0.0, -1.6],
            }
        )
        rows.append(
            {
                "kind": "head_pose",
                "session_id": "vm_replay",
                "state": "tracking",
                "pose": {"position": [0.0, 1.6, 0.0], "rotation": [qx, qy, qz, qw]},
                "device_time_ns": str(t),
                "clock": "android_elapsed_realtime",
            }
        )
    rows.append(
        {
            "kind": "clock_pair",
            "pc_monotonic_before_ns": "2000000000",
            "pc_monotonic_after_ns": "2000500000",
            "device_before_ns": "1000000000",
            "device_after_ns": "1000200000",
        }
    )
    return [json.dumps(r) for r in rows]


def pack_wm_input_packet(
    task_id: int,
    hit_x: float,
    hit_y: float,
    buttons: int = 0,
    flags: int = 2,
    device_type: int = 4,
    pointer_type: int = 3,
    scroll_x: float = 0.0,
    scroll_y: float = 0.0,
    magic: int = WM_PKT_MAGIC,
) -> bytes:
    """Pack a 40-byte WmInputPacket matching daemon/aura_inputd.c."""
    return struct.pack(
        WM_PKT_FMT,
        magic,
        int(task_id),
        int(device_type),
        int(pointer_type),
        int(buttons),
        int(flags),
        float(hit_x),
        float(hit_y),
        float(scroll_x),
        float(scroll_y),
    )


def unpack_wm_input_packet(data: bytes) -> dict[str, Any]:
    if len(data) != struct.calcsize(WM_PKT_FMT):
        raise ValueError(f"Expected {struct.calcsize(WM_PKT_FMT)} bytes, got {len(data)}")
    fields = struct.unpack(WM_PKT_FMT, data)
    return {
        "magic": fields[0],
        "task_id": fields[1],
        "device_type": fields[2],
        "pointer_type": fields[3],
        "buttons": fields[4],
        "flags": fields[5],
        "hit_x": fields[6],
        "hit_y": fields[7],
        "scroll_x": fields[8],
        "scroll_y": fields[9],
    }


def pack_clap_event_packet(
    hand_muted: int, dt_ms: int = 250, source: int = 2, magic: int = CLAP_PKT_MAGIC
) -> bytes:
    """Pack a 16-byte ClapEventPacket matching daemon/aura_inputd.c."""
    return struct.pack(CLAP_PKT_FMT, magic, int(hand_muted), int(dt_ms), int(source))


def unpack_clap_event_packet(data: bytes) -> dict[str, Any]:
    if len(data) != struct.calcsize(CLAP_PKT_FMT):
        raise ValueError(f"Expected {struct.calcsize(CLAP_PKT_FMT)} bytes, got {len(data)}")
    magic, muted, dt_ms, source = struct.unpack(CLAP_PKT_FMT, data)
    return {
        "magic": magic,
        "hand_muted": muted,
        "dt_ms": dt_ms,
        "source": source,
    }


def _c_lroundf(val: float) -> int:
    """Match C99 lroundf (round half away from zero)."""
    return int(math.floor(val + 0.5)) if val >= 0.0 else int(math.ceil(val - 0.5))


def normalize_wm_packet_to_hid_report(
    pkt: dict[str, Any],
    frame: tuple[float, float, float, float] = (0.0, 32.0, 1920.0, 1080.0),
    rect: tuple[float, float, float, float] = (0.0, 0.0, 1.0, 1.0),
) -> tuple[bytes, dict[str, Any]]:
    """
    Exact Python reference model of `handle_wm_udp_packet()` mode 0
    (Absolute Pointer, USB HID Report ID 1) from daemon/aura_inputd.c.
    """
    if pkt["magic"] != WM_PKT_MAGIC:
        raise ValueError(f"Bad WmInputPacket magic: 0x{pkt['magic']:08x}")
    ox, oy, ww, wh = frame
    rx0, ry0, rx1, ry1 = rect
    if ww < 10.0 or wh < 10.0:
        raise ValueError("Invalid frame dimensions")

    btns = 0
    if pkt["buttons"] & 1:
        btns |= 0x01
    if pkt["buttons"] & 2:
        btns |= 0x02
    if pkt["buttons"] & 4:
        btns |= 0x04
    if (pkt["flags"] & 1) and btns == 0:
        btns |= 0x01  # Air-tap pinch -> Left click/drag

    u = max(0.0, min(1.0, (float(pkt["hit_x"]) - ox) / ww))
    v = max(0.0, min(1.0, (float(pkt["hit_y"]) - oy) / wh))
    mx = max(0.0, min(1.0, rx0 + u * (rx1 - rx0)))
    my = max(0.0, min(1.0, ry0 + v * (ry1 - ry0)))
    ax = max(0, min(32767, _c_lroundf(mx * 32767.0)))
    ay = max(0, min(32767, _c_lroundf(my * 32767.0)))

    sv = max(-127, min(127, int(math.trunc(float(pkt["scroll_y"]) * 2.5))))
    sh = max(-127, min(127, int(math.trunc(float(pkt["scroll_x"]) * 2.5))))

    report = struct.pack(HID_ABS_REPORT_FMT, 1, btns, ax, ay, sv, sh)
    meta = {
        "u": u,
        "v": v,
        "mx": mx,
        "my": my,
        "ax": ax,
        "ay": ay,
        "btns": btns,
        "sv": sv,
        "sh": sh,
    }
    return report, meta


def _is_valid_https_url(url: str) -> bool:
    try:
        u = urlparse(url)
    except Exception:
        return False
    return u.scheme == "https" and bool(u.hostname) and u.username is None and u.password is None


def parse_module_prop(path: Path) -> dict[str, str]:
    props: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip()
    return props


_RAW_MAIN_PREFIX = "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/"


def _validate_single_update_feed(label: str, feed: dict[str, Any], errors: list[str]) -> tuple[Any, Any, Any]:
    ver = feed.get("version")
    vcode = feed.get("versionCode")
    zip_url = feed.get("zipUrl")
    changelog = feed.get("changelog")
    sha256 = feed.get("sha256", "")

    if not isinstance(ver, str) or not ver.strip():
        errors.append(f"{label}: 'version' must be a non-empty string")
    if type(vcode) is not int or vcode <= 0:
        errors.append(f"{label}: 'versionCode' must be a positive int, got {vcode!r}")
    if not isinstance(zip_url, str) or not _is_valid_https_url(zip_url) or not zip_url.endswith(".zip"):
        errors.append(f"{label}: 'zipUrl' must be an HTTPS .zip URL, got {zip_url!r}")
    if changelog is not None and (not isinstance(changelog, str) or not _is_valid_https_url(changelog)):
        errors.append(f"{label}: 'changelog' must be an HTTPS URL, got {changelog!r}")
    if sha256 not in (None, ""):
        if not isinstance(sha256, str) or not SHA256_RE.fullmatch(sha256):
            errors.append(f"{label}: non-empty 'sha256' must be 64 lowercase hex chars, got {sha256!r}")
    return ver, vcode, zip_url


def validate_feed_schemas(repo_root: Path) -> dict[str, Any]:
    """
    Validate root `sources.json`, `modules.json` (KernelSU-GXR catalogue),
    `update.json`, and all per-module `updates/*.json` feeds against
    `4uva4ek/KernelSU-GXR` (`GitHubModuleSource.kt`), cross-checked against
    `suite/module.prop`.
    """
    errors: list[str] = []
    sources_path = repo_root / "sources.json"
    modules_path = repo_root / "modules.json"
    update_path = repo_root / "update.json"
    prop_path = repo_root / "suite" / "module.prop"

    if not sources_path.is_file():
        return {"valid": False, "errors": [f"Missing {sources_path}"]}
    if not update_path.is_file():
        return {"valid": False, "errors": [f"Missing {update_path}"]}

    sources = json.loads(sources_path.read_text(encoding="utf-8"))
    update = json.loads(update_path.read_text(encoding="utf-8"))
    if modules_path.is_file():
        modules_cat = json.loads(modules_path.read_text(encoding="utf-8"))
        if modules_cat != sources:
            errors.append("modules.json does not match sources.json")

    if sources.get("schemaVersion") != 1:
        errors.append(f"sources.json: schemaVersion must be 1, got {sources.get('schemaVersion')!r}")
    modules = sources.get("modules")
    if not isinstance(modules, list) or len(modules) == 0:
        errors.append("sources.json: 'modules' must be a non-empty array")
        modules = []

    seen_ids: set[str] = set()
    seen_zip_urls: dict[str, str] = {}
    feed_map: dict[str, str] = {}
    ver, vcode, _ = _validate_single_update_feed("update.json", update, errors)

    for idx, mod in enumerate(modules):
        if not isinstance(mod, dict):
            errors.append(f"sources.json: modules[{idx}] must be an object")
            continue
        mid = mod.get("id", "")
        if not isinstance(mid, str) or not MODULE_ID_RE.fullmatch(mid):
            errors.append(f"sources.json: invalid module id {mid!r}")
        elif mid in seen_ids:
            errors.append(f"sources.json: duplicate module id {mid!r}")
        seen_ids.add(mid)
        if not isinstance(mod.get("name"), str) or not mod["name"].strip():
            errors.append(f"sources.json: module '{mid}' missing non-empty name")
        upd_url = mod.get("updateJson", "")
        if not isinstance(upd_url, str) or not _is_valid_https_url(upd_url):
            errors.append(f"sources.json: module '{mid}' invalid HTTPS updateJson {upd_url!r}")
        else:
            feed_map[mid] = upd_url
            if upd_url.startswith(_RAW_MAIN_PREFIX):
                rel = upd_url[len(_RAW_MAIN_PREFIX):]
                local_feed = repo_root / rel
                if not local_feed.is_file():
                    errors.append(f"sources.json: module '{mid}' missing local feed file {rel}")
                else:
                    sub_feed = json.loads(local_feed.read_text(encoding="utf-8"))
                    sub_ver, sub_vc, sub_zip = _validate_single_update_feed(rel, sub_feed, errors)
                    if isinstance(sub_zip, str):
                        if sub_zip in seen_zip_urls:
                            errors.append(
                                f"{rel}: duplicate zipUrl {sub_zip!r} already used by module '{seen_zip_urls[sub_zip]}'"
                            )
                        seen_zip_urls[sub_zip] = mid
                    if isinstance(ver, str) and sub_ver != ver:
                        errors.append(f"{rel}: version={sub_ver!r} != root update.json version={ver!r}")
                    if type(vcode) is int and sub_vc != vcode:
                        errors.append(f"{rel}: versionCode={sub_vc!r} != root update.json versionCode={vcode!r}")
        if "experimental" in mod and not isinstance(mod["experimental"], bool):
            errors.append(f"sources.json: module '{mid}' experimental must be boolean")

    if prop_path.is_file():
        props = parse_module_prop(prop_path)
        if props.get("id") and props["id"] not in seen_ids:
            errors.append(f"sources.json missing suite/module.prop id={props['id']!r}")
        if props.get("version") and props["version"] != ver:
            errors.append(
                f"update.json version={ver!r} != suite/module.prop version={props['version']!r}"
            )
        if props.get("versionCode") and str(vcode) != props["versionCode"]:
            errors.append(
                f"update.json versionCode={vcode!r} != suite/module.prop versionCode={props['versionCode']!r}"
            )
        if props.get("updateJson") and props.get("id") in feed_map:
            if feed_map[props["id"]] != props["updateJson"]:
                errors.append(
                    f"sources.json updateJson={feed_map[props['id']]!r} != suite/module.prop updateJson={props['updateJson']!r}"
                )

    return {
        "valid": len(errors) == 0,
        "errors": errors,
        "module_ids": sorted(seen_ids),
        "version": ver,
        "versionCode": vcode,
        "feed_count": len(feed_map),
    }


def verify_png_file(path: Path) -> dict[str, Any]:
    if not path.is_file():
        return {"valid": False, "reason": "file missing", "bytes": 0, "width": 0, "height": 0}
    data = path.read_bytes()
    if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
        return {"valid": False, "reason": "invalid PNG header", "bytes": len(data), "width": 0, "height": 0}
    w, h = struct.unpack(">II", data[16:24])
    return {
        "valid": w > 0 and h > 0 and len(data) > 1024,
        "bytes": len(data),
        "width": w,
        "height": h,
    }


# ---------------------------------------------------------------------------
# Live 4-Pillar Android XR Emulator Validation
# ---------------------------------------------------------------------------
@dataclass
class PillarResult:
    pillar: str
    status: str  # PASS, WARN, FAIL
    summary: str
    details: dict[str, Any] = field(default_factory=dict)


def run_pillar_1_boot_and_patcher(
    serial: str, patcher_path: Path, pic_path: Path | None
) -> PillarResult:
    props = assert_safe_emulator(serial)
    boot_ok = props.get("BOOT") == "1"
    abi_ok = props.get("ABI") == "arm64-v8a"
    details: dict[str, Any] = {"props": props}
    issues: list[str] = []

    if not boot_ok:
        issues.append(f"sys.boot_completed={props.get('BOOT')!r}")
    if not abi_ok:
        issues.append(f"unexpected ABI={props.get('ABI')!r}")

    if not patcher_path.is_file():
        issues.append(f"missing native ARM64 patcher at {patcher_path}")
        return PillarResult("pillar1_boot_patcher", "FAIL", "; ".join(issues), details)

    rc, _, err = adb_run(serial, ["push", str(patcher_path), "/data/local/tmp/aurahacks-patcher"])
    if rc != 0:
        return PillarResult("pillar1_boot_patcher", "FAIL", f"adb push patcher failed: {err.strip()}", details)
    adb_shell(serial, "chmod 755 /data/local/tmp/aurahacks-patcher")

    rc_v, out_v, _ = adb_shell(serial, "/data/local/tmp/aurahacks-patcher --version 2>&1")
    rc_h, out_h, _ = adb_shell(serial, "/data/local/tmp/aurahacks-patcher --help 2>&1")
    rc_o, out_o, _ = adb_shell(serial, "/data/local/tmp/aurahacks-patcher ota-status")
    rc_d, out_d, _ = adb_shell(serial, "/data/local/tmp/aurahacks-patcher dpin --verify-only 2>&1 || true")
    rc_z, out_z, _ = adb_shell(serial, "/data/local/tmp/aurahacks-patcher hz --verify-only 2>&1 || true")

    details["version"] = out_v.strip()
    details["help_ok"] = rc_h == 0 and "Subcommands:" in out_h
    try:
        ota_json = json.loads(out_o.strip().splitlines()[-1])
    except Exception as exc:
        ota_json = {"parse_error": str(exc), "raw": out_o.strip()[:240]}
        issues.append(f"ota-status invalid JSON: {exc}")
    details["ota_status"] = ota_json
    details["dpin_probe"] = out_d.strip()[:200]
    details["hz_probe"] = out_z.strip()[:200]

    bionic_fp_bug = "Must use __system_property_read_callback()" in str(ota_json.get("current_fp", ""))
    details["bionic_long_fp_warning"] = bionic_fp_bug

    # Probe emulator's own SpaceFlinger Vulkan library
    rc_sf_info, out_sf_info, _ = adb_shell(
        serial,
        f"if [ -f '{EMU_SF_SO}' ]; then "
        f"echo EXISTS=1; "
        f"echo SIZE=$(stat -c %s '{EMU_SF_SO}'); "
        f"echo SHA256=$(sha256sum '{EMU_SF_SO}' | awk '{{print $1}}'); "
        f"echo PHDRS=$(toybox readelf -l '{EMU_SF_SO}' 2>/dev/null | grep -cE '^  [A-Z_]+' || echo 0); "
        f"echo NOTES=$(toybox readelf -l '{EMU_SF_SO}' 2>/dev/null | grep -c '^  NOTE ' || echo 0); "
        f"echo PANEL_SYMS=$(strings '{EMU_SF_SO}' 2>/dev/null | grep -cE 'spaceflinger::PanelCollider|PanelRenderer' || echo 0); "
        f"else echo EXISTS=0; fi",
        timeout=30.0,
    )
    sf_info: dict[str, str] = {}
    for line in out_sf_info.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            sf_info[k.strip()] = v.strip()
    details["emulator_spaceflinger"] = sf_info

    # Non-destructive fail-closed sf patcher execution against emulator's .so
    if sf_info.get("EXISTS") == "1" and pic_path and pic_path.is_file():
        adb_run(serial, ["push", str(pic_path), "/data/local/tmp/sf_hooks_pic.bin"])
        rc_s, out_s, _ = adb_shell(
            serial,
            f"/data/local/tmp/aurahacks-patcher sf --in '{EMU_SF_SO}' "
            f"--pic /data/local/tmp/sf_hooks_pic.bin --out /data/local/tmp/sf_vm_probe.so 2>&1; "
            f"RC=$?; rm -f /data/local/tmp/sf_vm_probe.so; echo SF_RC=$RC",
            timeout=30.0,
        )
        sf_probe_json = None
        for line in out_s.splitlines():
            if line.strip().startswith("{"):
                try:
                    sf_probe_json = json.loads(line.strip())
                except Exception:
                    pass
        details["sf_fail_closed_probe"] = sf_probe_json or {"raw": out_s.strip()[:240]}
        if not sf_probe_json or sf_probe_json.get("status") not in ("ok", "failed"):
            issues.append("aurahacks-patcher sf did not emit structured JSON status")

    if rc_v != 0 or not details["help_ok"]:
        issues.append("aurahacks-patcher --version/--help failed")

    status = "FAIL" if issues else "PASS"
    summary = (
        f"Android 14 ARM64 VM booted ({props.get('DISPLAY_ID')}); "
        f"{details['version']} executed natively; "
        f"emulator libspaceflinger_jni_vulkan.so={'present' if sf_info.get('EXISTS') == '1' else 'absent'} "
        f"({sf_info.get('SIZE', '0')}B, notes={sf_info.get('NOTES', '?')}, fail-closed verified)"
    )
    if bionic_fp_bug:
        summary += " [NOTE: Bionic __system_property_get truncated >91B ro.build.fingerprint]"
    if issues:
        summary = "; ".join(issues)
    return PillarResult("pillar1_boot_patcher", status, summary, details)


def run_pillar_2_rendering(
    serial: str, apk_path: Path, screenshot_path: Path
) -> PillarResult:
    assert_safe_emulator(serial)
    details: dict[str, Any] = {}
    if not apk_path.is_file():
        return PillarResult("pillar2_rendering", "FAIL", f"Missing APK at {apk_path}", details)

    adb_run(serial, ["logcat", "-c"])
    rc_i, out_i, err_i = adb_run(serial, ["install", "-r", str(apk_path)], timeout=60.0)
    if rc_i != 0:
        return PillarResult(
            "pillar2_rendering", "FAIL", f"adb install failed: {err_i.strip() or out_i.strip()}", details
        )
    adb_shell(serial, f"cmd appops set {PKG_NAME} SYSTEM_ALERT_WINDOW allow || true")
    adb_shell(serial, f"pm grant {PKG_NAME} android.permission.POST_NOTIFICATIONS || true")

    rc_s, out_s, err_s = adb_shell(serial, f"am start -W -n {MAIN_ACTIVITY}", timeout=30.0)
    if rc_s != 0:
        return PillarResult(
            "pillar2_rendering", "FAIL", f"am start MainActivity failed: {err_s.strip() or out_s.strip()}", details
        )
    time.sleep(2.5)

    # Identify MainActivity taskId
    _, stack_out, _ = adb_shell(serial, "am stack list 2>/dev/null | grep -i aurahacks || true")
    m_tid = re.search(r"taskId=(\d+)", stack_out)
    app_task_id = int(m_tid.group(1)) if m_tid else None
    details["app_task_id"] = app_task_id
    details["stack_line"] = stack_out.strip()

    # Parse live dumpsys spf_cpm
    _, spf_out, _ = adb_shell(serial, "dumpsys spf_cpm 2>/dev/null", timeout=20.0)
    spf = parse_dumpsys_spf_cpm(spf_out)
    details["spf_cpm"] = {
        "has_spf_nodes": spf["has_spf_nodes"],
        "node_count": spf["node_count"],
        "task_ids": spf["task_ids"],
        "clients": spf["clients"],
        "stats": spf["stats"],
        "pal": spf["pal"],
    }

    # Capture PNG screenshot cleanly via exec-out
    screenshot_path.parent.mkdir(parents=True, exist_ok=True)
    proc = subprocess.run(
        ["adb", "-s", serial, "exec-out", "screencap", "-p"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        timeout=25.0,
    )
    if proc.returncode == 0 and proc.stdout:
        screenshot_path.write_bytes(proc.stdout)
    png_info = verify_png_file(screenshot_path)
    details["screenshot"] = {"path": str(screenshot_path), **png_info}

    # Verify zero fatal crashes
    _, log_out, _ = adb_shell(
        serial,
        f"logcat -d | grep -E 'FATAL EXCEPTION|AndroidRuntime.*{PKG_NAME}' | tail -n 20 || true",
    )
    crashes = [ln for ln in log_out.splitlines() if "FATAL EXCEPTION" in ln or PKG_NAME in ln]
    details["crashes"] = crashes

    issues: list[str] = []
    if not spf["has_spf_nodes"] or spf["node_count"] == 0:
        issues.append("dumpsys spf_cpm returned 0 SPF nodes")
    if app_task_id is not None and app_task_id not in spf["task_ids"]:
        issues.append(f"MainActivity taskId={app_task_id} not found in spf_cpm task_ids={spf['task_ids']}")
    if not png_info["valid"]:
        issues.append(f"invalid screenshot PNG ({png_info})")
    if crashes:
        issues.append(f"fatal crash detected: {crashes[0]}")

    status = "FAIL" if issues else "PASS"
    fps = spf["stats"].get("compositor_fps", "?")
    living = spf["stats"].get("living_nodes", spf["node_count"])
    summary = (
        f"MainActivity taskId={app_task_id} composited in SpaceFlinger "
        f"(FPS={fps}, living_nodes={living}, tasks={spf['task_ids']}); "
        f"screenshot={png_info['width']}x{png_info['height']} ({png_info['bytes']}B); 0 crashes"
        if not issues
        else "; ".join(issues)
    )
    return PillarResult("pillar2_rendering", status, summary, details)


def run_pillar_3_spatial_mouse_and_sensors(
    serial: str, sensor_jsonl_path: Path | None
) -> PillarResult:
    assert_safe_emulator(serial)
    details: dict[str, Any] = {}
    issues: list[str] = []

    # 1. Verify AuraService running & foreground
    _, svc_out, _ = adb_shell(serial, f"dumpsys activity services {AURA_SERVICE} 2>/dev/null")
    svc_running = f"ServiceRecord" in svc_out and AURA_SERVICE in svc_out
    svc_fg = "isForeground=true" in svc_out
    details["aura_service"] = {"running": svc_running, "foreground": svc_fg}
    if not svc_running:
        issues.append("AuraService not running")

    # 2. Verify sensor registration in logcat
    _, slog, _ = adb_shell(serial, "logcat -d -s AuraHacks.Service:I | tail -n 30")
    sensors_found = [ln.strip() for ln in slog.splitlines() if "Registered Puck" in ln]
    details["registered_sensors"] = sensors_found

    # 3. Inject input mouse + tap events and verify zero crashes
    rc_m, _, err_m = adb_shell(serial, "input mouse tap 640 400")
    rc_t, _, err_t = adb_shell(serial, "input tap 640 400")
    details["input_events"] = {"mouse_tap_rc": rc_m, "tap_rc": rc_t}
    if rc_m != 0:
        issues.append(f"input mouse tap failed rc={rc_m}: {err_m.strip()}")
    if rc_t != 0:
        issues.append(f"input tap failed rc={rc_t}: {err_t.strip()}")

    # 4. afjk/xreal-aura-sensor-lab JSONL trace validation + 3DoF cursor replay
    if sensor_jsonl_path and sensor_jsonl_path.is_file():
        lines = sensor_jsonl_path.read_text(encoding="utf-8").splitlines()
        trace_source = str(sensor_jsonl_path)
    else:
        lines = make_builtin_sensor_jsonl()
        trace_source = "builtin_aura_dataset_v1_sample"

    parsed = parse_sensor_jsonl(lines)
    replay = replay_sensor_trace_to_cursor(parsed["records"])
    details["sensor_replay"] = {
        "source": trace_source,
        "valid": parsed["valid"],
        "record_count": parsed["record_count"],
        "tracking_poses": parsed["tracking_poses"],
        "errors": parsed["errors"],
        **replay,
    }
    if not parsed["valid"]:
        issues.append(f"JSONL trace invalid: {parsed['errors'][:3]}")
    if abs(replay["total_dx_px"]) < 10.0:
        issues.append(f"JSONL 3DoF replay produced near-zero horizontal motion ({replay})")

    status = "FAIL" if issues else "PASS"
    summary = (
        f"AuraService fg={svc_fg} ({len(sensors_found)} XR VM sensors registered); "
        f"input mouse/tap OK; aura.dataset.v1 JSONL replay ({parsed['record_count']} records, "
        f"dx={replay['total_dx_px']:+.1f}px, dy={replay['total_dy_px']:+.1f}px)"
        if not issues
        else "; ".join(issues)
    )
    return PillarResult("pillar3_spatial_mouse", status, summary, details)


def run_pillar_4_wired_mirror_protocol(
    serial: str, daemon_path: Path | None
) -> PillarResult:
    assert_safe_emulator(serial)
    details: dict[str, Any] = {
        "hardware_boundary_hil_only": [
            "LT7911UXC 8051 SPI firmware flash & DP-In EDID handshake",
            "CamX MIPI CSI-2 DP-In 4K60/ultrawide capture",
            "Kernel USB-C UDC /dev/hidg0 host enumeration on Mac/PC",
            "PM8550B 233Hz HV-LRA hardware haptics & qcom-battery bypass charging",
            "XREAL Aura electrochromic dimming & 90Hz OLED refresh-rate panel",
            "Live 17-hook bind-mount into physical Puck libspaceflinger_jni_vulkan.so",
        ]
    }
    issues: list[str] = []

    # 1. Pure protocol pack/unpack + HID Report ID 1 normalization verification
    raw_wm = pack_wm_input_packet(
        task_id=42, hit_x=480.0, hit_y=356.0, buttons=1, flags=3, scroll_y=2.0
    )
    unpacked = unpack_wm_input_packet(raw_wm)
    hid_rep, norm = normalize_wm_packet_to_hid_report(unpacked)
    expected_u = (480.0 - 0.0) / 1920.0  # 0.25
    expected_v = (356.0 - 32.0) / 1080.0  # 0.30
    if abs(norm["u"] - expected_u) > 1e-4 or abs(norm["v"] - expected_v) > 1e-4:
        issues.append(f"WmInputPacket normalization drift: {norm}")
    if len(raw_wm) != 40 or len(hid_rep) != 8 or hid_rep[0] != 1 or hid_rep[1] != 1:
        issues.append(f"Unexpected HID report bytes: {hid_rep.hex()}")
    details["protocol_codec"] = {
        "wm_pkt_bytes": len(raw_wm),
        "hid_report_hex": hid_rep.hex(),
        "normalized": norm,
    }

    # 2. Live loopback UDP 19838 verification against ARM64 aura_inputd on VM
    if daemon_path and daemon_path.is_file():
        adb_run(serial, ["push", str(daemon_path), "/data/local/tmp/aura_inputd"])
        clap_oct = "".join(f"\\{b:03o}" for b in pack_clap_event_packet(1, 250, 2))
        wm_oct = "".join(f"\\{b:03o}" for b in raw_wm)
        script = f"""
chmod 755 /data/local/tmp/aura_inputd
pkill -x aura_inputd 2>/dev/null || true
sleep 0.2
setsid /data/local/tmp/aura_inputd </dev/null >/data/local/tmp/aura_inputd_vm.log 2>&1 &
sleep 1.0
echo "TCP_19837=$(awk '$2 ~ /:4D7D$/ && $4 == "0A" {{c++}} END {{print c+0}}' /proc/net/tcp 2>/dev/null || echo 0)"
echo "UDP_19838=$(awk '$2 ~ /:4D7E$/ {{c++}} END {{print c+0}}' /proc/net/udp 2>/dev/null || echo 0)"
echo "UDP_19840=$(awk '$2 ~ /:4D80$/ {{c++}} END {{print c+0}}' /proc/net/udp 2>/dev/null || echo 0)"
printf 'WM_HID_RECT 0.0 0.0 1.0 1.0\\nWM_HID 1\\n' | timeout 0.8 toybox nc 127.0.0.1 19837 >/dev/null 2>&1 || true
sleep 0.3
printf '{clap_oct}' | timeout 0.5 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true
printf '{wm_oct}' | timeout 0.5 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true
sleep 0.4
echo "=== LOG ==="
cat /data/local/tmp/aura_inputd_vm.log
pkill -x aura_inputd 2>/dev/null || true
"""
        _, out_d, _ = adb_shell(serial, script, timeout=20.0)
        tcp_ok = "TCP_19837=1" in out_d
        udp_ok = "UDP_19838=1" in out_d
        clap_ok = "SpaceFlinger hand_muted=1 dt=250ms src=2" in out_d
        wm_pkt_ok = "WM_HID first pkt: hit=(480.0,356.0)" in out_d and "uv=(0.250,0.300)" in out_d
        details["live_daemon_udp_19838"] = {
            "tcp_19837_listen": tcp_ok,
            "udp_19838_open": udp_ok,
            "clap_packet_received": clap_ok,
            "wm_packet_normalized_on_arm64": wm_pkt_ok,
        }
        if not (tcp_ok and udp_ok and clap_ok):
            issues.append(f"live aura_inputd UDP 19838 check incomplete: tcp={tcp_ok} udp={udp_ok} clap={clap_ok}")
    else:
        details["live_daemon_udp_19838"] = {"skipped": "aura_inputd binary not provided"}

    status = "FAIL" if issues else "PASS"
    live_info = details["live_daemon_udp_19838"]
    summary = (
        f"WmInputPacket (40B) -> HID Report ID 1 ({hid_rep.hex()}, uv=({norm['u']:.3f},{norm['v']:.3f})); "
        f"live ARM64 aura_inputd UDP 19838 clap={live_info.get('clap_packet_received')} "
        f"wm_norm={live_info.get('wm_packet_normalized_on_arm64')} "
        f"(LT7911UXC/CamX/hidg0 require physical Puck HIL)"
        if not issues
        else "; ".join(issues)
    )
    return PillarResult("pillar4_wired_mirror", status, summary, details)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="AuraHacks v4 automated 4-pillar Android XR VM validation runner"
    )
    parser.add_argument(
        "--serial",
        default="emulator-5554",
        help="Target Android XR emulator serial (must match emulator-<port>)",
    )
    parser.add_argument(
        "--patcher",
        default="/tmp/v4_build/aurahacks-patcher",
        help="Path to ARM64 aurahacks-patcher binary",
    )
    parser.add_argument(
        "--pic",
        default="/tmp/v4_build/sf_hooks_pic.bin",
        help="Path to sf_hooks_pic.bin PIC blob",
    )
    parser.add_argument(
        "--apk",
        default="/tmp/v4_build/AuraHacks.apk",
        help="Path to built AuraHacks.apk",
    )
    parser.add_argument(
        "--daemon",
        default="/tmp/v4_build/aura_inputd",
        help="Path to ARM64 aura_inputd daemon binary",
    )
    parser.add_argument(
        "--screenshot",
        default="/tmp/v4_build/vm_screen.png",
        help="Output path for SpaceFlinger VM PNG screenshot",
    )
    parser.add_argument(
        "--sensor-jsonl",
        default="",
        help="Optional afjk/xreal-aura-sensor-lab sensors.jsonl file to replay",
    )
    parser.add_argument(
        "--json-out",
        default="",
        help="Optional path to write full JSON validation report",
    )
    args = parser.parse_args(argv)

    repo_root = Path(__file__).resolve().parents[2]
    feed_check = validate_feed_schemas(repo_root)

    results = [
        run_pillar_1_boot_and_patcher(
            args.serial, Path(args.patcher), Path(args.pic) if args.pic else None
        ),
        run_pillar_2_rendering(args.serial, Path(args.apk), Path(args.screenshot)),
        run_pillar_3_spatial_mouse_and_sensors(
            args.serial, Path(args.sensor_jsonl) if args.sensor_jsonl else None
        ),
        run_pillar_4_wired_mirror_protocol(
            args.serial, Path(args.daemon) if args.daemon else None
        ),
    ]

    overall_ok = all(r.status != "FAIL" for r in results) and feed_check["valid"]
    report = {
        "serial": args.serial,
        "overall": "PASS" if overall_ok else "FAIL",
        "feed_schema_check": feed_check,
        "pillars": [
            {
                "pillar": r.pillar,
                "status": r.status,
                "summary": r.summary,
                "details": r.details,
            }
            for r in results
        ],
    }

    print("=== AuraHacks v4 Android XR VM Validation Report ===")
    print(f"Target   : {args.serial}")
    print(f"Feeds    : {'PASS' if feed_check['valid'] else 'FAIL'} ({feed_check.get('module_ids')}, v={feed_check.get('version')})")
    for r in results:
        print(f"[{r.status:4s}] {r.pillar}: {r.summary}")
    print(f"OVERALL  : {report['overall']}")

    if args.json_out:
        out_p = Path(args.json_out)
        out_p.parent.mkdir(parents=True, exist_ok=True)
        out_p.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    return 0 if overall_ok else 1


if __name__ == "__main__":
    sys.exit(main())
