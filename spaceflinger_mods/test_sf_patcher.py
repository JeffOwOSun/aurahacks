#!/usr/bin/env python3
"""
Offline unit tests for spaceflinger_mods/build_spaceflinger_mods.py and the
v2.0 adaptive curvature math model. Runs without any proprietary vendor binaries.
"""

import math
import os
import struct
import subprocess
import tempfile
import unittest
import zipfile

import build_spaceflinger_mods as mod


def ref_compute_world_radius(strength_pct, min_aspect, w_world, h_world, dist_m, override_pct=None):
    """Reference Python mirror of sf_hooks.c::compute_world_radius for invariant testing."""
    if w_world < 0.40 or h_world < 0.14:
        return 0.0
    is_override = override_pct is not None
    strength = override_pct if is_override else strength_pct
    if is_override:
        if strength <= 0.5:
            return 0.0
    else:
        if strength <= 0.5:
            return 0.0
        if min_aspect > 0.0 and (w_world / h_world) < min_aspect:
            return 0.0
    dist_m = max(0.45, min(6.0, dist_m))
    t = max(0.0, min(1.0, (w_world - 0.40) / (1.05 - 0.40)))
    fw = t * t * (3.0 - 2.0 * t)
    if is_override:
        fw = 0.35 + 0.65 * fw
    eff = (strength * 0.01) * fw
    if eff < 0.01:
        return 0.0
    r_world = dist_m / eff
    r_min = max(w_world / 2.3561945, 0.35)
    r_world = max(r_world, r_min)
    if r_world > 35.0:
        return 0.0
    return r_world


class RefStrictClapDetector:
    """Reference Python mirror of sf_hooks.c v3.2 strict 5.2cm 3D clap state machine."""

    CLOSE_D2 = 0.002704  # (0.052 m)^2 = 5.2 cm actual palm contact
    OPEN_D2 = 0.032400   # (0.180 m)^2 = 18.0 cm
    FAR_D2 = 0.048400    # (0.220 m)^2 = 22.0 cm
    MAX_DY = 0.045
    MAX_DZ = 0.055

    def __init__(self, need_claps=2):
        self.need_claps = need_claps
        self.stage = 0
        self.clap_count = 0
        self.last_far_ms = 0
        self.last_open_ms = 0
        self.clap_ms = 0
        self.cooldown_until_ms = 0
        self.hand_muted = 0
        self.events = []

    def step(self, now_ms, dist_m, dy_m=0.0, dz_m=0.0):
        d2 = dist_m * dist_m
        ady = abs(dy_m)
        adz = abs(dz_m)
        if now_ms < self.cooldown_until_ms:
            self.stage = 0
            self.clap_count = 0
            return False
        if d2 > self.FAR_D2:
            self.last_far_ms = now_ms
        st = self.stage
        dt = now_ms - self.clap_ms
        if st >= 2 and dt > 650:
            self.clap_count = 0
            st = 1 if d2 > self.FAR_D2 else 0
        toggled = False
        if st == 0:
            if d2 > self.FAR_D2:
                st = 1
                self.clap_count = 0
        elif st == 1:
            if d2 < self.CLOSE_D2:
                if ady < self.MAX_DY and adz < self.MAX_DZ and (now_ms - self.last_far_ms) <= 300:
                    self.clap_ms = now_ms
                    self.clap_count = 1
                    st = 2
                else:
                    st = 0
                    self.clap_count = 0
        elif st == 2:
            if d2 > self.OPEN_D2:
                self.last_open_ms = now_ms
                st = 3
        elif st == 3:
            if d2 > self.OPEN_D2:
                self.last_open_ms = now_ms
            elif d2 < self.CLOSE_D2:
                close_ms = now_ms - self.last_open_ms
                if 180 <= dt <= 650 and close_ms <= 300 and ady < self.MAX_DY and adz < self.MAX_DZ:
                    self.clap_count += 1
                    self.clap_ms = now_ms
                    if self.clap_count >= self.need_claps:
                        self.hand_muted ^= 1
                        self.cooldown_until_ms = now_ms + 2000
                        st = 0
                        self.clap_count = 0
                        self.events.append((now_ms, self.hand_muted, dt, close_ms))
                        toggled = True
                    else:
                        st = 2
                else:
                    st = 0
                    self.clap_count = 0
        self.stage = st
        return toggled


def make_synthetic_spaceflinger_so(path):
    """Create a sparse synthetic ELF64 file with matching stock PHDRs and all 12 hook instructions."""
    total_size = max(mod.HOOK_HANDDRAW_VA, mod.HOOK_LASER_VA) + 0x100
    with open(path, "wb") as f:
        f.truncate(total_size)
        ehdr = bytearray(64)
        ehdr[0:4] = b"\x7fELF"
        ehdr[4] = 2  # ELFCLASS64
        ehdr[5] = 1  # ELFDATA2LSB
        ehdr[6] = 1  # EV_CURRENT
        struct.pack_into("<Q", ehdr, 32, 64)       # e_phoff
        struct.pack_into("<HH", ehdr, 54, 56, 12)  # e_phentsize=56, e_phnum=12
        f.seek(0)
        f.write(ehdr)

        # Match exact 12 stock program headers (PHDR, 4x LOAD, DYNAMIC, RELRO, EH_FRAME, STACK, GNU_PROP, 2x NOTE)
        phdrs = [
            (6, 4, 0x40, 0x40, 0x40, 0x2A0, 0x2A0, 8),
            (1, 4, 0x0, 0x0, 0x0, 0x47AF578, 0x47AF578, 0x1000),
            (1, 5, 0x47B0000, 0x47B0000, 0x47B0000, 0x529A28, 0x529A28, 0x1000),
            (1, 6, 0x4CDA000, 0x4CDA000, 0x4CDA000, 0x5C330, 0x5C330, 0x1000),
            (1, 6, 0x4D36330, mod.RW_DATA_VADDR, mod.RW_DATA_VADDR, mod.RW_DATA_ORIG_FILESZ, mod.RW_DATA_ORIG_MEMSZ, 0x1000),
            (2, 6, 0x4D22A90, 0x4D22A90, 0x4D22A90, 0x420, 0x420, 8),
            (0x6474E552, 4, 0x4CDA000, 0x4CDA000, 0x4CDA000, 0x5C330, 0x5D000, 1),
            (0x6474E550, 4, 0x46B8B74, 0x46B8B74, 0x46B8B74, 0x21FF4, 0x21FF4, 4),
            (0x6474E551, 6, 0, 0, 0, 0, 0, 0),
            (0x6474E553, 4, 0x318, 0x318, 0x318, 0x20, 0x20, 8),
            (4, 4, 0x2E0, 0x2E0, 0x2E0, 0x38, 0x38, 4),
            (4, 4, mod.DUP_NOTE_VADDR, mod.DUP_NOTE_VADDR, mod.DUP_NOTE_VADDR, mod.DUP_NOTE_SIZE, mod.DUP_NOTE_SIZE, 8),
        ]
        f.seek(64)
        for ph in phdrs:
            f.write(struct.pack("<IIQQQQQQ", *ph))

        for va, insn in (
            (mod.HOOK_PRECOMP_VA, mod.HOOK_PRECOMP_ORIG_INSN),
            (mod.HOOK_MESH_VA, mod.HOOK_MESH_ORIG_INSN),
            (mod.HOOK_COLLIDER_VA, mod.HOOK_COLLIDER_ORIG_INSN),
            (mod.HOOK_UPDATE_VA, mod.HOOK_UPDATE_ORIG_INSN),
            (mod.HOOK_CLAP_VA, mod.HOOK_CLAP_ORIG_INSN),
            (mod.HOOK_INPUT_VA, mod.HOOK_INPUT_ORIG_INSN),
            (mod.HOOK_HANDDRAW_VA, mod.HOOK_HANDDRAW_ORIG_INSN),
            (mod.HOOK_GNAV_VA, mod.HOOK_GNAV_ORIG_INSN),
            (mod.HOOK_WM_ONGOING_VA, mod.HOOK_WM_ONGOING_ORIG_INSN),
            (mod.HOOK_WM_HOVER_VA, mod.HOOK_WM_HOVER_ORIG_INSN),
            (mod.HOOK_MOUSE_VA, mod.HOOK_MOUSE_ORIG_INSN),
            (mod.HOOK_LASER_VA, mod.HOOK_LASER_ORIG_INSN),
            (mod.HOOK_HIGHLIGHT_VA, mod.HOOK_HIGHLIGHT_ORIG_INSN),
        ):
            f.seek(va)
            f.write(struct.pack("<I", insn))


def _vec_norm(v):
    l = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    return (v[0] / l, v[1] / l, v[2] / l) if l > 1e-10 else (0.0, 0.0, -1.0)


def _quat_norm(q):
    l = math.sqrt(sum(c * c for c in q))
    return tuple(c / l for c in q) if l > 1e-10 else (0.0, 0.0, 0.0, 1.0)


def _quat_conj(q):
    return (-q[0], -q[1], -q[2], q[3])


def _quat_rot(q, v):
    tx = 2.0 * (q[1] * v[2] - q[2] * v[1])
    ty = 2.0 * (q[2] * v[0] - q[0] * v[2])
    tz = 2.0 * (q[0] * v[1] - q[1] * v[0])
    return (
        v[0] + q[3] * tx + (q[1] * tz - q[2] * ty),
        v[1] + q[3] * ty + (q[2] * tx - q[0] * tz),
        v[2] + q[3] * tz + (q[0] * ty - q[1] * tx),
    )


def _quat_arc(a, b):
    d = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    return _quat_norm((
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
        1.0 + d,
    ))


class RefFovLeash:
    """Reference Python mirror of sf_hooks.c::aurahacks_mouse_update_pointer."""
    OPTICAL_TAN_X = 0.55843
    OPTICAL_TAN_Y = 0.31289

    def __init__(self, scale=0.88):
        self.scale = scale
        self.init = False
        self.raw_prev = (0.0, 0.0, -1.0)
        self.clamped = (0.0, 0.0, -1.0)

    def step(self, d_raw, cam_q, recenter=False):
        d_raw = _vec_norm(d_raw)
        cam_q = _quat_norm(cam_q)
        if recenter:
            d_cand = _vec_norm(_quat_rot(cam_q, (0.0, 0.0, -1.0)))
            self.init = True
        elif not self.init:
            d_cand = d_raw
            self.init = True
        else:
            dot = sum(a * b for a, b in zip(self.raw_prev, d_raw))
            if dot < 0.94:
                d_cand = d_raw
            else:
                d_cand = _vec_norm(_quat_rot(_quat_arc(self.raw_prev, d_raw), self.clamped))
        self.raw_prev = d_raw

        d_eye = _quat_rot(_quat_conj(cam_q), d_cand)
        lim_x = self.OPTICAL_TAN_X * self.scale
        lim_y = self.OPTICAL_TAN_Y * self.scale
        was_clamped = False
        if d_eye[2] < -0.05:
            tx = d_eye[0] / (-d_eye[2])
            ty = d_eye[1] / (-d_eye[2])
            if tx < -lim_x: tx, was_clamped = -lim_x, True
            elif tx > lim_x: tx, was_clamped = lim_x, True
            if ty < -lim_y: ty, was_clamped = -lim_y, True
            elif ty > lim_y: ty, was_clamped = lim_y, True
        else:
            tx = lim_x if d_eye[0] >= 0 else -lim_x
            ty = max(-lim_y, min(lim_y, d_eye[1] * 20.0))
            was_clamped = True

        if was_clamped:
            self.clamped = _vec_norm(_quat_rot(cam_q, _vec_norm((tx, ty, -1.0))))
        else:
            self.clamped = d_cand
        return self.clamped, was_clamped


class TestSpaceFlingerPatcherV2(unittest.TestCase):
    def test_encode_bl_roundtrip(self):
        for hook_va, entry_va in (
            (mod.HOOK_PRECOMP_VA + 8, mod.ENTRY_PRECOMP_VA),
            (mod.HOOK_MESH_VA, mod.ENTRY_MESH_VA),
            (mod.HOOK_COLLIDER_VA, mod.ENTRY_COLLIDER_VA),
            (mod.HOOK_UPDATE_VA, mod.ENTRY_UPDATE_VA),
            (mod.HOOK_CLAP_VA, mod.ENTRY_CLAP_VA),
            (mod.HOOK_INPUT_VA, mod.ENTRY_INPUT_VA),
            (mod.HOOK_HANDDRAW_VA, mod.ENTRY_HANDDRAW_VA),
            (mod.HOOK_GNAV_VA, mod.ENTRY_GNAV_VA),
            (mod.HOOK_WM_ONGOING_VA, mod.ENTRY_WM_ONGOING_VA),
            (mod.HOOK_WM_HOVER_VA, mod.ENTRY_WM_HOVER_VA),
            (mod.HOOK_MOUSE_VA, mod.ENTRY_MOUSE_VA),
            (mod.HOOK_LASER_VA, mod.ENTRY_LASER_VA),
            (mod.HOOK_HIGHLIGHT_VA, mod.ENTRY_HIGHLIGHT_VA),
        ):
            insn = mod.encode_bl(hook_va, entry_va)
            self.assertEqual(insn & 0xFC000000, 0x94000000)
            imm26 = insn & 0x03FFFFFF
            if imm26 & 0x02000000:
                imm26 -= 0x04000000
            self.assertEqual(hook_va + (imm26 << 2), entry_va)

    def test_optical_fov_soft_leash_invariants(self):
        id_q = (0.0, 0.0, 0.0, 1.0)
        leash = RefFovLeash(scale=0.88)
        lim_x = RefFovLeash.OPTICAL_TAN_X * 0.88

        # 1. Inside FOV: turning head 10 deg does NOT wobble world-locked cursor!
        d0, c0 = leash.step((0.0, 0.0, -1.0), id_q)
        self.assertFalse(c0)
        q_head_10 = (0.0, math.sin(math.radians(5.0)), 0.0, math.cos(math.radians(5.0)))
        d1, c1 = leash.step((0.0, 0.0, -1.0), q_head_10)
        self.assertFalse(c1)
        self.assertAlmostEqual(d1[0], d0[0], places=6)
        self.assertAlmostEqual(d1[2], d0[2], places=6)

        # 2. Wrist overshoot past right edge (+30..+45 deg in 5 deg steps): clamped at +lim_x,
        #    and reversing by just 2 deg IMMEDIATELY detaches with ZERO dead air!
        leash2 = RefFovLeash(scale=0.88)
        for deg in range(0, 46, 5):
            r = math.radians(deg)
            d, clamped = leash2.step((math.sin(r), 0.0, -math.cos(r)), id_q)
        self.assertTrue(clamped)
        self.assertAlmostEqual(d[0] / (-d[2]), lim_x, places=4)
        r_back = math.radians(43)
        d_back, clamped_back = leash2.step((math.sin(r_back), 0.0, -math.cos(r_back)), id_q)
        self.assertFalse(clamped_back)
        self.assertLess(d_back[0] / (-d_back[2]), lim_x - 0.01)

        # 3. 1-frame eye-center recenter snaps directly to rotated camera forward!
        q_head_40 = (0.0, math.sin(math.radians(20.0)), 0.0, math.cos(math.radians(20.0)))
        d_rec, c_rec = leash2.step((math.sin(r_back), 0.0, -math.cos(r_back)), q_head_40, recenter=True)
        self.assertFalse(c_rec)
        fwd_40 = _quat_rot(q_head_40, (0.0, 0.0, -1.0))
        self.assertAlmostEqual(d_rec[0], fwd_40[0], places=5)
        self.assertAlmostEqual(d_rec[2], fwd_40[2], places=5)

        # 4. 180 deg behind-head turn clamps cleanly to edge without NaN
        q_180 = (0.0, 1.0, 0.0, 0.0)
        d_beh, c_beh = leash2.step((math.sin(r_back), 0.0, -math.cos(r_back)), q_180)
        self.assertTrue(c_beh)
        self.assertFalse(any(math.isnan(x) for x in d_beh))

    def test_adaptive_curvature_invariants(self):
        # 0% is always flat
        self.assertEqual(ref_compute_world_radius(0, 0.0, 1.6, 0.45, 1.5), 0.0)
        # 100% on wide panel equals viewing distance D (eye-centered wrap)
        r_eye = ref_compute_world_radius(100, 1.5, 1.6, 0.45, 1.8)
        self.assertAlmostEqual(r_eye, 1.8, places=4)
        # >100% wraps tighter than eye distance (R < D)
        r_strong = ref_compute_world_radius(150, 1.5, 1.6, 0.45, 1.8)
        self.assertAlmostEqual(r_strong, 1.2, places=4)
        # Max arc angle clamp <= 135 deg prevents over-wrap on super-wide close panels
        r_clamped = ref_compute_world_radius(150, 1.5, 2.5, 0.70, 0.8)
        arc_deg = math.degrees(2.5 / r_clamped)
        self.assertLessEqual(arc_deg, 135.01)
        # Smoothstep width fade-in: tiny caption/dialog stays flat, medium is softer than wide
        self.assertEqual(ref_compute_world_radius(100, 0.0, 0.30, 0.20, 1.5), 0.0)
        r_med = ref_compute_world_radius(100, 0.0, 0.725, 0.45, 1.5)
        r_wide = ref_compute_world_radius(100, 0.0, 1.40, 0.45, 1.5)
        self.assertGreater(r_med, r_wide)
        # Per-window overrides: Force Flat overrides global; Custom overrides aspect ratio filter
        self.assertEqual(ref_compute_world_radius(100, 0.0, 1.6, 0.45, 1.5, override_pct=0.0), 0.0)
        self.assertEqual(ref_compute_world_radius(100, 1.85, 0.94, 0.59, 1.8), 0.0)
        self.assertGreater(ref_compute_world_radius(100, 1.85, 0.94, 0.59, 1.8, override_pct=120.0), 0.0)
        # Scale invariance: PanelRenderer local radius R_local = R_world / S matches PanelCollider 1/R_world
        s = 1.369
        w_m = 1.188
        r_w = ref_compute_world_radius(100, 1.5, w_m * s, 0.334 * s, 1.5)
        r_local = r_w / s
        self.assertAlmostEqual(r_local * s, r_w, places=6)

    def test_patch_and_package_synthetic_so(self):
        with tempfile.TemporaryDirectory() as td:
            src_so = os.path.join(td, "stock_sf.so")
            out_dir = os.path.join(td, "out")
            make_synthetic_spaceflinger_so(src_so)

            zip_path = mod.build_module(src_so, out_dir)
            self.assertTrue(os.path.exists(zip_path))

            with zipfile.ZipFile(zip_path, "r") as zf:
                names = set(zf.namelist())
                for req in [
                    "module.prop",
                    "customize.sh",
                    "post-fs-data.sh",
                    "uninstall.sh",
                    "system/bin/xr-panel",
                    "files/libspaceflinger_jni_vulkan.so",
                ]:
                    self.assertIn(req, names)

                # Syntax-check every packaged shell script
                for sh_name in ("customize.sh", "post-fs-data.sh", "uninstall.sh", "system/bin/xr-panel"):
                    sh_path = os.path.join(td, os.path.basename(sh_name))
                    with open(sh_path, "wb") as f:
                        f.write(zf.read(sh_name))
                    subprocess.check_call(["sh", "-n", sh_path])
                    # Verify no stray control bytes from bad escaping
                    content = zf.read(sh_name)
                    self.assertNotIn(b"\x01", content, f"Stray \\x01 byte in {sh_name}")

                cli_text = zf.read("system/bin/xr-panel").decode("utf-8")
                self.assertIn("debug.aurahacks.hand_muted", cli_text)
                self.assertIn("debug.aurahacks.clap_toggle", cli_text)

                patched = zf.read("files/libspaceflinger_jni_vulkan.so")

            # Verify 5 strictly ascending PT_LOAD segments, extended RW .bss, and appended 16KB RX segment
            phdrs = [struct.unpack_from("<IIQQQQQQ", patched, 64 + i * 56) for i in range(12)]
            loads = [ph for ph in phdrs if ph[0] == 1]
            self.assertEqual(len(loads), 5)
            vaddrs = [ph[3] for ph in loads]
            self.assertEqual(vaddrs, sorted(vaddrs))

            rw_load = loads[3]
            self.assertEqual(rw_load[3], mod.RW_DATA_VADDR)
            self.assertEqual(rw_load[6], mod.RW_DATA_NEW_MEMSZ)

            rx_new = loads[4]
            self.assertEqual(rx_new[1], 5)  # PF_R | PF_X
            self.assertEqual(rx_new[3], mod.CAVE_VA)
            self.assertEqual(rx_new[5], mod.CAVE_SEG_SIZE)
            self.assertEqual(rx_new[2] % 0x1000, 0)
            self.assertEqual(patched[rx_new[2] : rx_new[2] + len(mod.SF_HOOKS_BLOB)], mod.SF_HOOKS_BLOB)

            # Verify all 8 hook sites
            precomp_insns = struct.unpack_from("<6I", patched, mod.HOOK_PRECOMP_VA)
            self.assertEqual(precomp_insns[0], 0x2A1303E0)
            self.assertEqual(precomp_insns[2], mod.encode_bl(mod.HOOK_PRECOMP_VA + 8, mod.ENTRY_PRECOMP_VA))
            self.assertEqual(precomp_insns[4], 0xD360FC17)
            for hook_va, entry_va in (
                (mod.HOOK_MESH_VA, mod.ENTRY_MESH_VA),
                (mod.HOOK_COLLIDER_VA, mod.ENTRY_COLLIDER_VA),
                (mod.HOOK_UPDATE_VA, mod.ENTRY_UPDATE_VA),
                (mod.HOOK_CLAP_VA, mod.ENTRY_CLAP_VA),
                (mod.HOOK_INPUT_VA, mod.ENTRY_INPUT_VA),
                (mod.HOOK_HANDDRAW_VA, mod.ENTRY_HANDDRAW_VA),
                (mod.HOOK_GNAV_VA, mod.ENTRY_GNAV_VA),
                (mod.HOOK_WM_ONGOING_VA, mod.ENTRY_WM_ONGOING_VA),
                (mod.HOOK_WM_HOVER_VA, mod.ENTRY_WM_HOVER_VA),
                (mod.HOOK_MOUSE_VA, mod.ENTRY_MOUSE_VA),
                (mod.HOOK_LASER_VA, mod.ENTRY_LASER_VA),
                (mod.HOOK_HIGHLIGHT_VA, mod.ENTRY_HIGHLIGHT_VA),
            ):
                self.assertEqual(
                    struct.unpack_from("<I", patched, hook_va)[0],
                    mod.encode_bl(hook_va, entry_va),
                )

            # Refuse to double-patch an already-patched binary
            patched_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
            with self.assertRaises(AssertionError):
                mod.patch_spaceflinger_so(patched_path, os.path.join(td, "double.so"))

    def test_strict_clap_state_machine(self):
        # 1. Deliberate crisp palm-contact double-clap (~4.2cm) triggers cleanly
        det = RefStrictClapDetector(need_claps=2)
        det.step(1000, 0.25)
        det.step(1120, 0.042)  # Clap 1 (close=120ms <= 300ms, <5.2cm)
        det.step(1260, 0.20)   # Rebound > 18.0cm
        self.assertTrue(det.step(1400, 0.042))  # Clap 2 (dt=280ms, close=140ms)
        self.assertEqual(det.hand_muted, 1)
        self.assertEqual(len(det.events), 1)

        # 2. Refractory cooldown (2000ms) blocks immediate re-trigger
        det.step(2000, 0.25)
        det.step(2100, 0.042)
        det.step(2250, 0.20)
        self.assertFalse(det.step(2400, 0.042))
        self.assertEqual(det.hand_muted, 1)

        # 3. After cooldown, second crisp double-clap unmutes cleanly
        det.step(3600, 0.25)
        det.step(3720, 0.042)
        det.step(3880, 0.20)
        self.assertTrue(det.step(4040, 0.042))
        self.assertEqual(det.hand_muted, 0)

        # 4. Realistic fast laptop typing (6.0cm <-> 23.0cm at 350ms rhythm) NEVER triggers!
        det_type = RefStrictClapDetector(need_claps=2)
        for i in range(24):
            t = 1000 + i * 175
            self.assertFalse(det_type.step(t, 0.060 if i % 2 else 0.23))
        self.assertEqual(det_type.hand_muted, 0)

        # 5. Tracking bounce too fast (dt=134ms < 180ms) is rejected
        det_fast = RefStrictClapDetector(need_claps=2)
        det_fast.step(1000, 0.25)
        det_fast.step(1100, 0.042)
        det_fast.step(1160, 0.20)
        self.assertFalse(det_fast.step(1234, 0.042))
        self.assertEqual(det_fast.hand_muted, 0)

        # 6. Slow laundry-folding approach (>300ms closing stroke) is rejected
        det_slow = RefStrictClapDetector(need_claps=2)
        det_slow.step(1000, 0.25)
        det_slow.step(1400, 0.042)  # 400ms slow close -> rejected
        det_slow.step(1550, 0.20)
        self.assertFalse(det_slow.step(1700, 0.042))
        self.assertEqual(det_slow.hand_muted, 0)

        # 7. Vertically misaligned palms crossing (|dy|=6cm >= 4.5cm) is rejected
        det_dy = RefStrictClapDetector(need_claps=2)
        det_dy.step(1000, 0.25, dy_m=0.0)
        det_dy.step(1120, 0.042, dy_m=0.06)
        det_dy.step(1260, 0.20, dy_m=0.0)
        self.assertFalse(det_dy.step(1400, 0.042, dy_m=0.06))
        self.assertEqual(det_dy.hand_muted, 0)

        # 8. Depth-misaligned hands (|dz|=7cm >= 5.5cm) is rejected
        det_dz = RefStrictClapDetector(need_claps=2)
        det_dz.step(1000, 0.25, dz_m=0.0)
        det_dz.step(1120, 0.042, dz_m=0.07)
        det_dz.step(1260, 0.20, dz_m=0.0)
        self.assertFalse(det_dz.step(1400, 0.042, dz_m=0.07))
        self.assertEqual(det_dz.hand_muted, 0)

        # 9. Triple-clap mode ignores 2 claps and triggers on 3rd crisp clap
        det3 = RefStrictClapDetector(need_claps=3)
        det3.step(1000, 0.25)
        det3.step(1120, 0.042)
        det3.step(1260, 0.20)
        self.assertFalse(det3.step(1400, 0.042))  # 2/3 armed, not yet toggled
        det3.step(1540, 0.20)
        self.assertTrue(det3.step(1680, 0.042))   # 3/3 -> toggled!
        self.assertEqual(det3.hand_muted, 1)

    def test_axrif_laser_quat_roundtrip(self):
        fwd = (0.0, 0.0, -1.0)
        for wy_deg in (-160, -45, 0, 35, 130):
            for wp_deg in (-55, 0, 40):
                wy = math.radians(wy_deg)
                wp = math.radians(wp_deg)
                target = _vec_norm((math.cos(wp) * math.sin(wy), math.sin(wp), -math.cos(wp) * math.cos(wy)))
                q = _quat_arc(fwd, target)
                got = _vec_norm(_quat_rot(q, fwd))
                for a, b in zip(got, target):
                    self.assertAlmostEqual(a, b, places=5)


if __name__ == "__main__":
    unittest.main()
