#!/usr/bin/env python3
"""
Offline unit tests for AuraHacks CI Train (tests/hil/run_hil.py, tools/ci-train,
and .github/workflows/ci-train.yml invariants).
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


class TestRiskTierAndOrthogonalPlanning(unittest.TestCase):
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
        plan = run_hil.plan_hil_actions(["README.md", "tools/ci-train"])
        self.assertFalse(plan["deploy_userspace"])
        self.assertFalse(plan["deploy_spaceflinger"])
        self.assertFalse(plan["has_firmware"])

    def test_tier1_app_and_daemon_with_probes(self):
        tier, probes = run_hil.classify_changed_files([
            "daemon/aura_inputd.c",
            "app/src/com/xreal/aurahacks/TempleHudView.java",
            "99_aurahacks.sh",
        ])
        self.assertEqual(tier, 1)
        self.assertIn("dim", probes)
        self.assertIn("audio", probes)
        self.assertIn("lra", probes)
        self.assertIn("input_v2", probes)
        self.assertIn("ui", probes)

    def test_tier2_spaceflinger_wins_over_tier1_and_deploys_both_orthogonally(self):
        files = [
            "app/src/com/xreal/aurahacks/MainActivity.java",
            "daemon/aura_inputd.c",
            "spaceflinger_mods/sf_hooks.c",
        ]
        tier, probes = run_hil.classify_changed_files(files)
        self.assertEqual(tier, 2)
        self.assertIn("sf", probes)
        self.assertIn("laser", probes)
        self.assertIn("lra", probes)
        self.assertIn("ui", probes)
        # Critical regression test: modifying SpaceFlinger MUST NOT skip userspace deploy!
        plan = run_hil.plan_hil_actions(files)
        self.assertTrue(plan["deploy_userspace"])
        self.assertTrue(plan["deploy_spaceflinger"])

    def test_spaceflinger_readme_only_does_not_trigger_sf_deploy(self):
        plan = run_hil.plan_hil_actions(["spaceflinger_mods/README.md"])
        self.assertEqual(plan["tier"], 2)
        self.assertFalse(plan["deploy_spaceflinger"])
        self.assertFalse(plan["deploy_userspace"])

    def test_patcher_code_triggers_tier2_spaceflinger_deploy(self):
        plan = run_hil.plan_hil_actions(["patcher/sf_patcher.c"])
        self.assertEqual(plan["tier"], 2)
        self.assertTrue(plan["deploy_spaceflinger"])
        self.assertFalse(plan["deploy_userspace"])
        self.assertIn("sf", plan["probes"])
        self.assertIn("laser", plan["probes"])
        plan_md = run_hil.plan_hil_actions(["patcher/README.md"])
        self.assertEqual(plan_md["tier"], 2)
        self.assertFalse(plan_md["deploy_spaceflinger"])

    def test_tier3_dpin_firmware_never_downgraded(self):
        tier, probes = run_hil.classify_changed_files([
            "spaceflinger_mods/README.md",
            "dpin_ultrawide/build_dpin_ultrawide.py",
        ])
        self.assertEqual(tier, 3)
        self.assertIn("dpin", probes)
        self.assertIn("sf", probes)

    def test_sync_puck_forces_full_orthogonal_deploy_and_probes(self):
        plan = run_hil.plan_hil_actions([], sync_puck=True)
        self.assertTrue(plan["deploy_userspace"])
        self.assertTrue(plan["deploy_spaceflinger"])
        for p in ("sf", "dim", "audio", "usbhid", "lra", "input_v2", "laser", "ui"):
            self.assertIn(p, plan["probes"])


class TestFailClosedLiveVerificationGate(unittest.TestCase):
    def test_live_verified_requires_every_modified_subsystem_sha_verified(self):
        both = {"deploy_userspace": True, "deploy_spaceflinger": True}
        self.assertTrue(
            run_hil.compute_live_verified(both, "PASS", False, True, True, "192.168.50.198:5555")
        )
        # WARN (e.g. thermal status 3) still passes ONLY when both subsystems were deployed & SHA-verified
        self.assertTrue(
            run_hil.compute_live_verified(both, "WARN", False, True, True, "192.168.50.198:5555")
        )
        # Missing SpaceFlinger live deploy MUST fail-closed!
        self.assertFalse(
            run_hil.compute_live_verified(both, "WARN", False, True, False, "192.168.50.198:5555")
        )
        # Missing userspace live deploy MUST fail-closed!
        self.assertFalse(
            run_hil.compute_live_verified(both, "PASS", False, False, True, "192.168.50.198:5555")
        )
        # Rollback or FAIL MUST fail-closed!
        self.assertFalse(
            run_hil.compute_live_verified(both, "FAIL", True, True, True, "192.168.50.198:5555")
        )
        # Offline Puck when deploy required MUST fail-closed!
        self.assertFalse(
            run_hil.compute_live_verified(both, "PASS", False, True, True, None)
        )
        # Tier 0 docs-only passes without device deploy
        docs_only = {"deploy_userspace": False, "deploy_spaceflinger": False}
        self.assertTrue(
            run_hil.compute_live_verified(docs_only, "PASS", False, False, False, None)
        )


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


class TestVerdictWorkflowAndEventPubSub(unittest.TestCase):
    def test_parse_latest_verdict_from_pr_comments(self):
        comments = [
            {"body": "Normal discussion comment"},
            {"body": 'First attempt\n<!-- ci-train-verdict:{"status":"EJECTED","pr":12,"main_sha":null} -->'},
            {"body": 'Second attempt\n<!-- ci-train-verdict:{"status":"LANDED","pr":12,"main_sha":"deadbeef1234","live_verified":true} -->'},
        ]
        v = ci_train.parse_verdict_from_comments(comments)
        self.assertIsNotNone(v)
        self.assertEqual(v["status"], "LANDED")
        self.assertEqual(v["main_sha"], "deadbeef1234")
        self.assertTrue(v["live_verified"])

    def test_local_events_pubsub_incremental_offset(self):
        with tempfile.TemporaryDirectory() as td:
            ev_path = os.path.join(td, "events.jsonl")
            evs, off = ci_train.read_new_local_events(ev_path, 0)
            self.assertEqual(evs, [])
            self.assertEqual(off, 0)

            with open(ev_path, "w", encoding="utf-8") as f:
                f.write(json.dumps({"type": "HIL_PASS", "pr": "7", "overall": "PASS", "live_verified": True}) + "\n")

            evs, off = ci_train.read_new_local_events(ev_path, off)
            self.assertEqual(len(evs), 1)
            self.assertEqual(evs[0]["pr"], "7")
            self.assertGreater(off, 0)

            evs2, off2 = ci_train.read_new_local_events(ev_path, off)
            self.assertEqual(evs2, [])
            self.assertEqual(off2, off)

    def test_markdown_report_renders_verified_artifacts_and_rollback_banner(self):
        report = {
            "overall": "FAIL",
            "tier_name": "tier2-system",
            "pr": "42",
            "sha": "1234567890abcdef",
            "puck_serial": "192.168.50.198:5555",
            "deploy_action": "deployed_spaceflinger_live+sf_rolled_back",
            "live_verified": False,
            "verified_artifacts": {"sf_so_sha256": "abcdef1234567890"},
            "rolled_back": True,
            "checks": [
                {"name": "puck_connection", "status": "PASS", "detail": "ok"},
                {"name": "verify:sf_live_sha", "status": "FAIL", "detail": "sha mismatch"},
            ],
        }
        md = run_hil.render_markdown_report(report)
        self.assertIn("Auto-Rollback Triggered", md)
        self.assertIn("`verify:sf_live_sha`", md)
        self.assertIn("Verified Live On-Device Artifacts", md)
        self.assertIn("`sf_so_sha256`: `abcdef1234567890`", md)
        self.assertIn("Live Verified", md)

    def test_personal_path_regex_catches_macos_home(self):
        fake_home = "/" + "Users" + "/alice/code/repo"
        self.assertIsNotNone(ci_train.PERSONAL_PATH_RE.search(fake_home))
        self.assertIsNone(ci_train.PERSONAL_PATH_RE.search("$HOME/code/repo"))

    def test_ci_train_workflow_guards_against_startup_failure_and_fake_pass(self):
        wf_path = os.path.join(REPO_ROOT, ".github", "workflows", "ci-train.yml")
        with open(wf_path, "r", encoding="utf-8") as f:
            wf = f.read()
        # Bare `${{ inputs.pr_number }}` causes startup_failure on pull_request_target events!
        self.assertNotIn("${{ inputs.pr_number }}", wf)
        self.assertIn("${{ github.event.inputs.pr_number }}", wf)
        # Finalize stage MUST enforce live_verified hard gate before merging!
        self.assertIn('hil_json.get("live_verified") is True', wf)
        self.assertIn("verified_artifacts", wf)

    def test_input_pipeline_invariant_gate_catches_dead_laser_and_clap_storms(self):
        # Healthy default state: laser_mode=0, hand_muted=0, 0 clap toggles -> PASS
        ok, st, _ = run_hil.evaluate_input_pipeline_state(0, 0, 0, 0)
        self.assertTrue(ok)
        self.assertEqual(st, "PASS")
        # Dead Hook 11 regression: laser_mode=1 while UDP 19839 is NOT bound -> FAIL!
        ok, st, det = run_hil.evaluate_input_pipeline_state(1, 0, 0, 0)
        self.assertFalse(ok)
        self.assertEqual(st, "FAIL")
        self.assertIn("19839", det)
        # Clap false-trigger storm while idle -> FAIL!
        ok, st, det = run_hil.evaluate_input_pipeline_state(0, 0, 0, 2)
        self.assertFalse(ok)
        self.assertEqual(st, "FAIL")
        self.assertIn("clap_toggle", det)
        # Active laser_mode=1 WITH UDP 19839 properly bound -> PASS
        ok, st, _ = run_hil.evaluate_input_pipeline_state(1, 1, 0, 0)
        self.assertTrue(ok)
        self.assertEqual(st, "PASS")
        # Glasses OFF-head after restart: laser_mode=1 with SF v3.2+ mounted -> PASS (binds on wake)
        ok, st, det = run_hil.evaluate_input_pipeline_state(1, 0, 0, 0, glasses_on=False, sf_laser_capable=True)
        self.assertTrue(ok)
        self.assertEqual(st, "PASS")
        self.assertIn("sf_v3.2+_armed", det)
        # Glasses OFF-head WITHOUT SF v3.2+ mounted -> FAIL!
        ok, st, _ = run_hil.evaluate_input_pipeline_state(1, 0, 0, 0, glasses_on=False, sf_laser_capable=False)
        self.assertFalse(ok)
        self.assertEqual(st, "FAIL")

    def test_uinput_silence_catches_synthetic_plus_minus_one_spam_but_allows_human_motion(self):
        # Quiet idle -> PASS
        ok, _ = run_hil.classify_uinput_rel_sample([])
        self.assertTrue(ok)
        # Synthetic alternating +1 / -1 REL_X keepalive spam (PR #5 bug!) -> FAIL!
        spam = [(0, 1 if i % 2 == 0 else -1) for i in range(60)]
        ok, det = run_hil.classify_uinput_rel_sample(spam)
        self.assertFalse(ok)
        self.assertIn("SPAM", det)
        # Genuine human waving Air Mouse during HIL run -> PASS!
        human = [(0, 4), (1, -3), (0, 6), (1, -5), (0, 8), (1, -4)] * 10
        ok, det = run_hil.classify_uinput_rel_sample(human)
        self.assertTrue(ok)
        self.assertIn("live user", det)

    def test_thermal_health_distinguishes_skin_fan_max_from_cpu_overheat(self):
        # Cool -> PASS
        st, _ = run_hil.evaluate_thermal_health(0, 48.0)
        self.assertEqual(st, "PASS")
        # axrpuck 42C virtual-skin fan-max under 4K DP-In + charging with cool 55C CPU -> WARN (not FAIL!)
        st, det = run_hil.evaluate_thermal_health(4, 54.6)
        self.assertEqual(st, "WARN")
        self.assertIn("skin fan-max", det)
        # Real CPU overheating (>=85C) -> FAIL regardless of thermal status!
        st, det = run_hil.evaluate_thermal_health(4, 86.2)
        self.assertEqual(st, "FAIL")
        self.assertIn("86.2C", det)
        # Emergency / Shutdown thermal status (>=5) -> FAIL!
        st, _ = run_hil.evaluate_thermal_health(5, 62.0)
        self.assertEqual(st, "FAIL")


if __name__ == "__main__":
    unittest.main()
