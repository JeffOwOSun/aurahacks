#!/usr/bin/env python3
"""
Offline unit tests for AuraHacks CI Train (tests/hil/run_hil.py & tools/ci-train).
Runs in GitHub Actions without any physical Puck hardware attached.
"""

import importlib.machinery
import importlib.util
import json
import os
import tempfile
import unittest

import run_hil

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def load_ci_train_module():
    path = os.path.join(REPO_ROOT, "tools", "ci-train")
    loader = importlib.machinery.SourceFileLoader("ci_train_cli", path)
    spec = importlib.util.spec_from_loader(loader.name, loader)
    mod = importlib.util.module_from_spec(spec)
    loader.exec_module(mod)
    return mod


ci_train = load_ci_train_module()


class TestRiskTierClassification(unittest.TestCase):
    def test_tier0_docs_and_tools_only(self):
        tier, probes = run_hil.classify_changed_files([
            "README.md",
            "docs/index.html",
            ".github/workflows/ci-train.yml",
            "tools/ci-train",
            "AGENTS.md",
        ])
        self.assertEqual(tier, 0)
        self.assertEqual(probes, [])

    def test_tier1_app_and_daemon_with_probes(self):
        tier, probes = run_hil.classify_changed_files([
            "daemon/aura_inputd.c",
            "app/src/com/xreal/aurahacks/TempleHudView.java",
            "99_aurahacks.sh",
        ])
        self.assertEqual(tier, 1)
        self.assertIn("dim", probes)
        self.assertIn("audio", probes)

    def test_tier2_spaceflinger_wins_over_tier1(self):
        tier, probes = run_hil.classify_changed_files([
            "app/src/com/xreal/aurahacks/MainActivity.java",
            "spaceflinger_mods/sf_hooks.c",
        ])
        self.assertEqual(tier, 2)
        self.assertIn("sf", probes)

    def test_tier3_dpin_firmware_never_downgraded(self):
        tier, probes = run_hil.classify_changed_files([
            "spaceflinger_mods/README.md",
            "dpin_ultrawide/build_dpin_ultrawide.py",
        ])
        self.assertEqual(tier, 3)
        self.assertIn("dpin", probes)
        self.assertIn("sf", probes)


class TestAdbPuckFiltering(unittest.TestCase):
    def test_strictly_ignores_non_puck_devices_and_prefers_wifi(self):
        sample = """List of devices attached
d4f50f3e               device usb:18874368X product:sun model:Retroid_Pocket_Duo device:sun transport_id:39
V2L66AX118613C         device usb:34603008X product:axros model:Android_XR_Puck device:axrpuck transport_id:107
192.168.50.198:5555    device product:axros model:Android_XR_Puck device:axrpuck transport_id:106
99999999               offline product:axros model:Android_XR_Puck device:axrpuck transport_id:108
"""
        serials = run_hil.parse_adb_puck_serials(sample)
        self.assertEqual(serials, ["192.168.50.198:5555", "V2L66AX118613C"])
        self.assertNotIn("d4f50f3e", serials)
        self.assertNotIn("99999999", serials)


class TestVerdictAndEventPubSub(unittest.TestCase):
    def test_parse_latest_verdict_from_pr_comments(self):
        comments = [
            {"body": "Normal discussion comment"},
            {"body": 'First attempt\n<!-- ci-train-verdict:{"status":"EJECTED","pr":12,"main_sha":null} -->'},
            {"body": 'Second attempt\n<!-- ci-train-verdict:{"status":"LANDED","pr":12,"main_sha":"deadbeef1234"} -->'},
        ]
        v = ci_train.parse_verdict_from_comments(comments)
        self.assertIsNotNone(v)
        self.assertEqual(v["status"], "LANDED")
        self.assertEqual(v["main_sha"], "deadbeef1234")

    def test_local_events_pubsub_incremental_offset(self):
        with tempfile.TemporaryDirectory() as td:
            ev_path = os.path.join(td, "events.jsonl")
            evs, off = ci_train.read_new_local_events(ev_path, 0)
            self.assertEqual(evs, [])
            self.assertEqual(off, 0)

            with open(ev_path, "w", encoding="utf-8") as f:
                f.write(json.dumps({"type": "HIL_PASS", "pr": "7", "overall": "PASS"}) + "\n")

            evs, off = ci_train.read_new_local_events(ev_path, off)
            self.assertEqual(len(evs), 1)
            self.assertEqual(evs[0]["pr"], "7")
            self.assertGreater(off, 0)

            evs2, off2 = ci_train.read_new_local_events(ev_path, off)
            self.assertEqual(evs2, [])
            self.assertEqual(off2, off)

    def test_markdown_report_renders_rollback_banner(self):
        report = {
            "overall": "FAIL",
            "tier_name": "tier1-userspace",
            "pr": "42",
            "sha": "1234567890abcdef",
            "puck_serial": "192.168.50.198:5555",
            "deploy_action": "probe_failed_rolled_back",
            "rolled_back": True,
            "checks": [
                {"name": "puck_connection", "status": "PASS", "detail": "ok"},
                {"name": "aura_inputd_rpc", "status": "FAIL", "detail": "timeout"},
            ],
        }
        md = run_hil.render_markdown_report(report)
        self.assertIn("Auto-Rollback Triggered", md)
        self.assertIn("`aura_inputd_rpc`", md)

    def test_personal_path_regex_catches_macos_home(self):
        fake_home = "/" + "Users" + "/alice/code/repo"
        self.assertIsNotNone(ci_train.PERSONAL_PATH_RE.search(fake_home))
        self.assertIsNone(ci_train.PERSONAL_PATH_RE.search("$HOME/code/repo"))


if __name__ == "__main__":
    unittest.main()
