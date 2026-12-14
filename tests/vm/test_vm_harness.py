#!/usr/bin/env python3
"""
Offline unit tests for AuraHacks v4 Android XR VM validation harness & feeds.

Runs completely offline in CI (zero emulator or physical Puck required):
  python3 -m unittest discover -s tests/vm -v
"""

from __future__ import annotations

import json
import math
import struct
import sys
import tempfile
import unittest
from pathlib import Path

VM_DIR = Path(__file__).resolve().parent
REPO_ROOT = VM_DIR.parent.parent
if str(VM_DIR) not in sys.path:
    sys.path.insert(0, str(VM_DIR))

import validate_vm as vm


SAMPLE_SPF_CPM = """\
SPF Nodes:
Node Root (stateIndex=0, z=0) id=1: 
visible on both (requested-vis=show) (stereo-override=no override) buffer=null worldLocked=false isSysUi=false
  Node space-root-task-6 (stateIndex=0, z=100) id=123: 
  visible on both (requested-vis=show) (stereo-override=no override) buffer=null worldLocked=true isSysUi=false
  ImpNodeIsActive=true ImpNodeLocalPosition=(0.000 0.000 0.000) ImpNodeWorldPosition=(0.000 1.600 0.000) ImpNodeWorldScale=(1.000 1.000 1.000)
    Node space-transform-task-6 (stateIndex=0, z=100) id=121: 
    visible on both (requested-vis=show) (stereo-override=no override) buffer=null cropVolume=(1.280 0.800 0.120) worldLocked=false isSysUi=false
    ImpNodeIsActive=true ImpNodeLocalPosition=(-0.000 -0.153 -1.743) ImpNodeWorldPosition=(0.000 1.447 -1.743) ImpNodeWorldScale=(1.747 1.747 1.747)
      Node window-task-6 (stateIndex=0, z=0) id=124: 
      visible on both (requested-vis=show) (stereo-override=no override) buffer=5120x2558 cornerRadius=(0.020 0.020) worldLocked=true isSysUi=false

XR Clients state:
 com.android.systemui.xrhomeenv: id=2
 shared:android.uid.systemui: id=1

Stats since reset:
  Compositor Frames: 2330, Compositor FPS: 75, Client Frames Latched Past Target: 0
  Compositor CPU Time (µs): min=0, max=5064, avg=950, med=818, std=582
  Compositor GPU Time (µs): min=0, max=15314, avg=1733, med=1459, std=1672
Number of living nodes: 129

PAL:
  running: 1
  hasPassthroughProvider: 1

XRHandDevice:
  minimumHandConfidence: 0.300000
  isInputTrackingEnabled: 0
"""


class SafetyGuardTests(unittest.TestCase):
    def test_emulator_serial_allowlist(self) -> None:
        self.assertTrue(vm.is_safe_emulator_serial("emulator-5554"))
        self.assertTrue(vm.is_safe_emulator_serial("emulator-5580"))
        for unsafe in (
            "",
            "192.168.50.198:5555",
            "V2L66AX118613C",
            "d4f50f3e",
            "emulator-5554; rm -rf /",
            "axrpuck",
        ):
            self.assertFalse(vm.is_safe_emulator_serial(unsafe), unsafe)

    def test_adb_run_rejects_physical_puck(self) -> None:
        with self.assertRaises(vm.SafetyError):
            vm.adb_run("192.168.50.198:5555", ["shell", "id"])
        with self.assertRaises(vm.SafetyError):
            vm.adb_run("V2L66AX118613C", ["devices"])


class SpfCpmParserTests(unittest.TestCase):
    def test_parse_real_xr_dumpsys_spf_cpm(self) -> None:
        parsed = vm.parse_dumpsys_spf_cpm(SAMPLE_SPF_CPM)
        self.assertTrue(parsed["has_spf_nodes"])
        self.assertEqual(parsed["node_count"], 4)
        self.assertEqual(parsed["task_ids"], [6])
        self.assertEqual(len(parsed["window_nodes"]), 1)
        self.assertEqual(len(parsed["transform_nodes"]), 1)

        xf = parsed["transform_nodes"][0]
        self.assertEqual(xf["id"], 121)
        self.assertEqual(xf["world_pos"], (0.0, 1.447, -1.743))
        self.assertEqual(xf["world_scale"], (1.747, 1.747, 1.747))
        self.assertEqual(xf["crop_volume"], (1.28, 0.8, 0.12))

        win = parsed["window_nodes"][0]
        self.assertEqual(win["buffer"], "5120x2558")
        self.assertTrue(win["world_locked"])

        self.assertEqual(parsed["clients"]["com.android.systemui.xrhomeenv"], 2)
        self.assertEqual(parsed["stats"]["compositor_fps"], 75)
        self.assertEqual(parsed["stats"]["compositor_frames"], 2330)
        self.assertEqual(parsed["stats"]["living_nodes"], 129)
        self.assertEqual(parsed["stats"]["gpu_avg_us"], 1733)
        self.assertEqual(parsed["pal"]["running"], 1)
        self.assertAlmostEqual(parsed["hand"]["minimumHandConfidence"], 0.3)


class SensorJsonlReplayTests(unittest.TestCase):
    def test_builtin_aura_dataset_v1_valid_and_replays(self) -> None:
        lines = vm.make_builtin_sensor_jsonl()
        parsed = vm.parse_sensor_jsonl(lines)
        self.assertTrue(parsed["valid"], parsed["errors"])
        self.assertEqual(parsed["tracking_poses"], 40)
        self.assertEqual(parsed["clock_pairs"], 1)
        self.assertEqual(parsed["sensor_counts"]["4"], 40)

        rep = vm.replay_sensor_trace_to_cursor(parsed["records"])
        self.assertEqual(rep["mode"], "gyro")
        self.assertEqual(rep["gyro_samples"], 40)
        self.assertGreater(rep["total_dx_px"], 200.0)
        self.assertLess(rep["total_dy_px"], -100.0)

        inv = vm.replay_sensor_trace_to_cursor(parsed["records"], inv_x=True, inv_y=True)
        self.assertAlmostEqual(inv["total_dx_px"], -rep["total_dx_px"], places=2)
        self.assertAlmostEqual(inv["total_dy_px"], -rep["total_dy_px"], places=2)

    def test_pose_only_quaternion_replay(self) -> None:
        rows = []
        for i in range(10):
            yaw = -0.02 * i
            rows.append(
                json.dumps(
                    {
                        "kind": "head_pose",
                        "session_id": "s1",
                        "state": "tracking",
                        "pose": {
                            "position": [0.0, 1.5, 0.0],
                            "rotation": [0.0, 0.0, math.sin(yaw / 2), math.cos(yaw / 2)],
                        },
                        "device_time_ns": str(1000 + i * 1000),
                        "clock": "android_elapsed_realtime",
                    }
                )
            )
        parsed = vm.parse_sensor_jsonl(rows)
        self.assertTrue(parsed["valid"], parsed["errors"])
        rep = vm.replay_sensor_trace_to_cursor(parsed["records"])
        self.assertEqual(rep["mode"], "pose")
        self.assertGreater(rep["total_dx_px"], 100.0)

    def test_rejects_bad_quat_and_nonmonotonic_time(self) -> None:
        bad_lines = [
            json.dumps({"kind": "sample", "sensor": "4", "device_time_ns": "200", "values": [0, 0, 0]}),
            json.dumps({"kind": "sample", "sensor": "4", "device_time_ns": "100", "values": [0, 0, 0]}),
            json.dumps(
                {
                    "kind": "head_pose",
                    "state": "tracking",
                    "pose": {"position": [0, 0, 0], "rotation": [1, 1, 1, 1]},
                }
            ),
            json.dumps(
                {
                    "kind": "clock_pair",
                    "pc_monotonic_before_ns": "500",
                    "pc_monotonic_after_ns": "350",
                    "device_before_ns": "100",
                    "device_after_ns": "200",
                }
            ),
            "{not valid json",
        ]
        parsed = vm.parse_sensor_jsonl(bad_lines)
        self.assertFalse(parsed["valid"])
        self.assertGreaterEqual(len(parsed["errors"]), 4)


class WiredMirrorProtocolTests(unittest.TestCase):
    def test_wm_input_packet_pack_unpack_and_normalize(self) -> None:
        raw = vm.pack_wm_input_packet(
            task_id=17,
            hit_x=480.0,
            hit_y=356.0,
            buttons=0,
            flags=3,  # air-tap pinch (bit0) + inside (bit1)
            scroll_x=-1.0,
            scroll_y=2.0,
        )
        self.assertEqual(len(raw), 40)
        pkt = vm.unpack_wm_input_packet(raw)
        self.assertEqual(pkt["magic"], vm.WM_PKT_MAGIC)
        self.assertEqual(pkt["task_id"], 17)

        rep, meta = vm.normalize_wm_packet_to_hid_report(
            pkt, frame=(0.0, 32.0, 1920.0, 1080.0), rect=(0.0, 0.0, 1.0, 1.0)
        )
        self.assertEqual(len(rep), 8)
        rid, btns, ax, ay, sv, sh = struct.unpack(vm.HID_ABS_REPORT_FMT, rep)
        self.assertEqual(rid, 1)
        self.assertEqual(btns, 1)  # air-tap pinch -> left click
        self.assertAlmostEqual(meta["u"], 0.25, places=5)
        self.assertAlmostEqual(meta["v"], 0.30, places=5)
        self.assertEqual(ax, 8192)
        self.assertEqual(ay, 9830)
        self.assertEqual(sv, 5)
        self.assertEqual(sh, -2)

    def test_wm_subrect_clamping_and_bad_magic(self) -> None:
        pkt = vm.unpack_wm_input_packet(
            vm.pack_wm_input_packet(task_id=1, hit_x=9999.0, hit_y=-50.0, buttons=2, flags=2)
        )
        rep, meta = vm.normalize_wm_packet_to_hid_report(pkt, rect=(0.1, 0.2, 0.9, 0.8))
        _, btns, ax, ay, _, _ = struct.unpack(vm.HID_ABS_REPORT_FMT, rep)
        self.assertEqual(btns, 2)
        self.assertAlmostEqual(meta["mx"], 0.9, places=5)
        self.assertAlmostEqual(meta["my"], 0.2, places=5)
        self.assertEqual(ax, round(0.9 * 32767))
        self.assertEqual(ay, round(0.2 * 32767))

        bad_pkt = vm.unpack_wm_input_packet(
            vm.pack_wm_input_packet(task_id=1, hit_x=10.0, hit_y=10.0, magic=0xDEADBEEF)
        )
        with self.assertRaises(ValueError):
            vm.normalize_wm_packet_to_hid_report(bad_pkt)

    def test_clap_event_packet_codec(self) -> None:
        raw = vm.pack_clap_event_packet(hand_muted=1, dt_ms=250, source=2)
        self.assertEqual(len(raw), 16)
        ev = vm.unpack_clap_event_packet(raw)
        self.assertEqual(ev["magic"], vm.CLAP_PKT_MAGIC)
        self.assertEqual(ev["hand_muted"], 1)
        self.assertEqual(ev["dt_ms"], 250)
        self.assertEqual(ev["source"], 2)


class FeedSchemaValidationTests(unittest.TestCase):
    def test_repo_sources_and_update_json_valid(self) -> None:
        res = vm.validate_feed_schemas(REPO_ROOT)
        self.assertTrue(res["valid"], res["errors"])
        expected_ids = [
            "aura_curved_panels",
            "aura_dpin_ultrawide",
            "aura_refresh_rate",
            "aura_spatial_mouse",
            "aurahacks_suite",
        ]
        self.assertEqual(res["module_ids"], expected_ids)
        self.assertEqual(res["feed_count"], 5)
        self.assertEqual(res["version"], "v4.0.0")
        self.assertEqual(res["versionCode"], 400)
        self.assertTrue((REPO_ROOT / "modules.json").is_file())
        self.assertEqual(
            json.loads((REPO_ROOT / "modules.json").read_text(encoding="utf-8")),
            json.loads((REPO_ROOT / "sources.json").read_text(encoding="utf-8")),
        )
        expected_zips = {
            "update.json": "AuraHacks-Suite-v4.zip",
            "updates/aura-refresh-rate.json": "aura-refresh-rate-v4.zip",
            "updates/aura-dpin-ultrawide.json": "aura-dpin-ultrawide-v4.zip",
            "updates/aura-curved-panels.json": "aura-curved-panels-v4.zip",
            "updates/aura-spatial-mouse.json": "aura-spatial-mouse-v4.zip",
        }
        for rel, zip_name in expected_zips.items():
            feed_path = REPO_ROOT / rel
            self.assertTrue(feed_path.is_file(), f"missing {rel}")
            feed = json.loads(feed_path.read_text(encoding="utf-8"))
            self.assertTrue(feed["zipUrl"].endswith("/" + zip_name), (rel, feed["zipUrl"]))

    def test_rejects_duplicate_zip_url_and_missing_local_feed(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "updates").mkdir()
            (root / "update.json").write_text(
                json.dumps(
                    {
                        "version": "v4.0.0",
                        "versionCode": 400,
                        "zipUrl": "https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks-Suite-v4.zip",
                        "sha256": "",
                    }
                ),
                encoding="utf-8",
            )
            (root / "updates" / "aura-refresh-rate.json").write_text(
                json.dumps(
                    {
                        "version": "v4.0.0",
                        "versionCode": 400,
                        "zipUrl": "https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks-Suite-v4.zip",
                        "sha256": "",
                    }
                ),
                encoding="utf-8",
            )
            cat = {
                "schemaVersion": 1,
                "modules": [
                    {
                        "id": "aurahacks_suite",
                        "name": "Suite",
                        "updateJson": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/update.json",
                    },
                    {
                        "id": "aura_refresh_rate",
                        "name": "Hz",
                        "updateJson": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-refresh-rate.json",
                    },
                    {
                        "id": "aura_dpin_ultrawide",
                        "name": "DP-In",
                        "updateJson": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-dpin-ultrawide.json",
                    },
                ],
            }
            (root / "sources.json").write_text(json.dumps(cat), encoding="utf-8")
            (root / "modules.json").write_text(json.dumps(cat), encoding="utf-8")
            res = vm.validate_feed_schemas(root)
            self.assertFalse(res["valid"])
            self.assertTrue(any("duplicate zipUrl" in e for e in res["errors"]), res["errors"])
            self.assertTrue(any("missing local feed file" in e for e in res["errors"]), res["errors"])

    def test_rejects_modules_json_drift_from_sources_json(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            base = {
                "schemaVersion": 1,
                "modules": [
                    {
                        "id": "aurahacks_suite",
                        "name": "AuraHacks-Suite",
                        "updateJson": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/update.json",
                    }
                ],
            }
            (root / "sources.json").write_text(json.dumps(base), encoding="utf-8")
            drifted = dict(base, name="Drifted Name")
            (root / "modules.json").write_text(json.dumps(drifted), encoding="utf-8")
            (root / "update.json").write_text(
                json.dumps(
                    {
                        "version": "v4.0.0",
                        "versionCode": 400,
                        "zipUrl": "https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks-Suite-v4.zip",
                        "sha256": "",
                    }
                ),
                encoding="utf-8",
            )
            res = vm.validate_feed_schemas(root)
            self.assertFalse(res["valid"])
            self.assertTrue(any("modules.json" in e for e in res["errors"]))

    def test_rejects_invalid_sha256_http_url_and_mismatched_prop(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "suite").mkdir()
            (root / "suite" / "module.prop").write_text(
                "id=aurahacks_suite\nversion=v4.0.0\nversionCode=400\n",
                encoding="utf-8",
            )
            (root / "sources.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 2,
                        "modules": [
                            {
                                "id": "aurahacks_suite",
                                "name": "AuraHacks",
                                "updateJson": "http://insecure.example/update.json",
                            }
                        ],
                    }
                ),
                encoding="utf-8",
            )
            (root / "update.json").write_text(
                json.dumps(
                    {
                        "version": "v4.0.1",
                        "versionCode": 401,
                        "zipUrl": "http://insecure.example/a.tar.gz",
                        "sha256": "not-a-valid-sha256",
                    }
                ),
                encoding="utf-8",
            )
            res = vm.validate_feed_schemas(root)
            self.assertFalse(res["valid"])
            self.assertGreaterEqual(len(res["errors"]), 5)

    def test_accepts_pinned_64_hex_sha256(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "sources.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "modules": [
                            {
                                "id": "aurahacks_suite",
                                "name": "AuraHacks-Suite",
                                "updateJson": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/update.json",
                            }
                        ],
                    }
                ),
                encoding="utf-8",
            )
            (root / "update.json").write_text(
                json.dumps(
                    {
                        "version": "v4.0.0",
                        "versionCode": 400,
                        "zipUrl": "https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks-Suite-v4.zip",
                        "changelog": "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/README.md",
                        "sha256": "a" * 64,
                    }
                ),
                encoding="utf-8",
            )
            res = vm.validate_feed_schemas(root)
            self.assertTrue(res["valid"], res["errors"])


class PngHeaderVerificationTests(unittest.TestCase):
    def test_valid_and_corrupt_png(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "ok.png"
            ihdr = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + b"IHDR" + struct.pack(">II", 2558, 2558) + b"\x00" * 2048
            p.write_bytes(ihdr)
            info = vm.verify_png_file(p)
            self.assertTrue(info["valid"])
            self.assertEqual((info["width"], info["height"]), (2558, 2558))

            bad = Path(td) / "bad.png"
            bad.write_bytes(b"not a png")
            self.assertFalse(vm.verify_png_file(bad)["valid"])


if __name__ == "__main__":
    unittest.main()
