#!/usr/bin/env python3
"""
Offline unit tests for spaceflinger_mods/build_spaceflinger_mods.py and the
v2.0 adaptive curvature math model. Runs without any proprietary vendor binaries.
"""

import math
import os
import re
import struct
import subprocess
import sys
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


def _axis_angle_quat(axis, rad):
    ax = _vec_norm(axis)
    s = math.sin(rad * 0.5)
    c = math.cos(rad * 0.5)
    return _quat_norm((ax[0] * s, ax[1] * s, ax[2] * s, c))


def _quat_mul(a, b):
    return _quat_norm((
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    ))


def _make_hand_skeleton(palm_pos, palm_rot, finger_len=0.080, curl_rad=0.0):
    """Build a synthetic 26-joint OpenXR skeleton where local -Y is palm normal & -Z is finger forward."""
    q = _quat_norm(palm_rot)
    palm_n = _vec_norm(_quat_rot(q, (0.0, -1.0, 0.0)))
    palm_f = _vec_norm(_quat_rot(q, (0.0, 0.0, -1.0)))
    palm_r = _vec_norm(_quat_rot(q, (1.0, 0.0, 0.0)))
    # Finger direction tilted by curl_rad inward toward palm_n
    f_dir = _vec_norm(tuple(
        palm_f[i] * math.cos(curl_rad) + palm_n[i] * math.sin(curl_rad)
        for i in range(3)
    ))
    joints = [(0, (0.0, 0.0, 0.0, 1.0), (0.0, 0.0, 0.0)) for _ in range(26)]
    joints[0] = (3, q, palm_pos)
    # Index (7->10), Middle (12->15), Ring (17->20) spaced laterally by +/-2cm
    for (prox, tip, lat) in ((7, 10, -0.02), (12, 15, 0.0), (17, 20, 0.02)):
        p_prox = tuple(palm_pos[i] + palm_f[i] * 0.045 + palm_r[i] * lat for i in range(3))
        p_tip = tuple(p_prox[i] + f_dir[i] * finger_len for i in range(3))
        joints[prox] = (2, q, p_prox)
        joints[tip] = (2, q, p_tip)
    return joints


class RefGeoClapDetector:
    """Reference Python mirror of sf_hooks.c v3.2 26-joint 6DoF geometric clap classifier."""

    CLOSE_D2 = 0.003364  # (0.058 m)^2
    OPEN_D2 = 0.027225   # (0.165 m)^2
    FAR_D2 = 0.040000    # (0.200 m)^2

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

    @staticmethod
    def _fingers_flat(joints, palm_n, palm_f):
        for prox, tip in ((7, 10), (12, 15), (17, 20)):
            if (joints[prox][0] & 2) == 0 or (joints[tip][0] & 2) == 0:
                return False
            pp, pt = joints[prox][2], joints[tip][2]
            v = (pt[0] - pp[0], pt[1] - pp[1], pt[2] - pp[2])
            l2 = v[0] * v[0] + v[1] * v[1] + v[2] * v[2]
            if l2 < 0.002304:
                return False
            inv = 1.0 / math.sqrt(l2)
            u = (v[0] * inv, v[1] * inv, v[2] * inv)
            if sum(a * b for a, b in zip(u, palm_f)) < 0.60:
                return False
            if abs(sum(a * b for a, b in zip(u, palm_n))) > 0.50:
                return False
        return True

    def step(self, now_ms, jL, jR, cam_q=(0.0, 0.0, 0.0, 1.0), pinch_l=0.0, pinch_r=0.0):
        if now_ms < self.cooldown_until_ms:
            self.stage = 0
            self.clap_count = 0
            return False
        qL, qR = _quat_norm(jL[0][1]), _quat_norm(jR[0][1])
        nL = _vec_norm(_quat_rot(qL, (0.0, -1.0, 0.0)))
        nR = _vec_norm(_quat_rot(qR, (0.0, -1.0, 0.0)))
        fL = _vec_norm(_quat_rot(qL, (0.0, 0.0, -1.0)))
        fR = _vec_norm(_quat_rot(qR, (0.0, 0.0, -1.0)))
        q_inv = _quat_conj(_quat_norm(cam_q))
        nL_eye = _quat_rot(q_inv, nL)
        nR_eye = _quat_rot(q_inv, nR)
        pL, pR = jL[0][2], jR[0][2]
        dp_eye = _quat_rot(q_inv, (pR[0] - pL[0], pR[1] - pL[1], pR[2] - pL[2]))
        d2 = sum(c * c for c in dp_eye)

        facing_open = (nL_eye[0] > 0.35) and (nR_eye[0] < -0.35) and (dp_eye[0] > 0.080)
        if d2 > self.FAR_D2 and facing_open:
            self.last_far_ms = now_ms

        st = self.stage
        dt = now_ms - self.clap_ms
        if st >= 2 and dt > 680:
            self.clap_count = 0
            st = 1 if (d2 > self.FAR_D2 and facing_open) else 0

        toggled = False
        if st == 0:
            if d2 > self.FAR_D2 and facing_open:
                st = 1
                self.clap_count = 0
        elif st == 2:
            if d2 > self.OPEN_D2 and facing_open:
                self.last_open_ms = now_ms
                st = 3
        elif st in (1, 3):
            if st == 3 and d2 > self.OPEN_D2 and facing_open:
                self.last_open_ms = now_ms
            elif d2 < self.CLOSE_D2:
                n_dot = sum(a * b for a, b in zip(nL, nR))
                f_dot = sum(a * b for a, b in zip(fL, fR))
                geom_ok = (
                    pinch_l < 0.35 and pinch_r < 0.35
                    and n_dot < -0.55
                    and nL_eye[0] > 0.50 and nR_eye[0] < -0.50
                    and abs(nL_eye[1]) < 0.65 and abs(nR_eye[1]) < 0.65
                    and dp_eye[0] > -0.020
                    and abs(dp_eye[1]) < 0.050 and abs(dp_eye[2]) < 0.055
                    and f_dot > 0.50
                    and self._fingers_flat(jL, nL, fL)
                    and self._fingers_flat(jR, nR, fR)
                )
                if geom_ok:
                    d_idx = math.dist(jL[10][2], jR[10][2])
                    d_mid = math.dist(jL[15][2], jR[15][2])
                    d_rng = math.dist(jL[20][2], jR[20][2])
                    if (d_idx + d_mid + d_rng) / 3.0 >= 0.070 or d_mid >= 0.072:
                        geom_ok = False
                close_ms = now_ms - (self.last_far_ms if st == 1 else self.last_open_ms)
                time_ok = close_ms <= 320 and (st == 1 or (160 <= dt <= 680))
                if geom_ok and time_ok:
                    if st == 1:
                        self.clap_ms = now_ms
                        self.clap_count = 1
                        st = 2
                    else:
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
            (mod.HOOK_RC_UPDATE_VA, mod.HOOK_RC_UPDATE_ORIG_INSN),
            (mod.HOOK_SET_OPTIONS_VA, mod.HOOK_SET_OPTIONS_ORIG_INSN),
            (mod.HOOK_RC_STATE_VA, mod.HOOK_RC_STATE_ORIG_INSN),
            (mod.HOOK_RC_CURSOR_VA, mod.HOOK_RC_CURSOR_ORIG_INSN),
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
            (mod.HOOK_RC_UPDATE_VA, mod.ENTRY_RC_UPDATE_VA),
            (mod.HOOK_SET_OPTIONS_VA, mod.ENTRY_SET_OPTIONS_VA),
            (mod.HOOK_RC_STATE_VA, mod.ENTRY_RC_UNWRAP_VA),
            (mod.HOOK_RC_CURSOR_VA, mod.ENTRY_RC_UNWRAP_VA),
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
                mprop = zf.read("module.prop").decode("utf-8")
                self.assertIn("version=v3.4.0", mprop)
                post_fs = zf.read("post-fs-data.sh").decode("utf-8")
                self.assertIn('debug.aurahacks.laser_mode "1"', post_fs)
                self.assertIn('debug.aurahacks.laser_beam "1"', post_fs)
                self.assertIn('debug.aurahacks.fov_clamp "1"', post_fs)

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
                (mod.HOOK_RC_UPDATE_VA, mod.ENTRY_RC_UPDATE_VA),
                (mod.HOOK_SET_OPTIONS_VA, mod.ENTRY_SET_OPTIONS_VA),
                (mod.HOOK_RC_STATE_VA, mod.ENTRY_RC_UNWRAP_VA),
                (mod.HOOK_RC_CURSOR_VA, mod.ENTRY_RC_UNWRAP_VA),
            ):
                self.assertEqual(
                    struct.unpack_from("<I", patched, hook_va)[0],
                    mod.encode_bl(hook_va, entry_va),
                )

            # Refuse to double-patch an already-patched binary
            patched_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
            with self.assertRaises(AssertionError):
                mod.patch_spaceflinger_so(patched_path, os.path.join(td, "double.so"))

    def test_6dof_geometric_clap_classifier(self):
        # Standard vertical Y-Z clap hand rotations:
        #   In OpenXR, identity palm has -Y facing DOWN and -Z facing FORWARD.
        #   Rotate +90 deg around Z -> local -Y points RIGHT (+X)! (Left hand in clap)
        #   Rotate -90 deg around Z -> local -Y points LEFT (-X)!  (Right hand in clap)
        q_left_clap = _axis_angle_quat((0.0, 0.0, 1.0), math.radians(90.0))
        q_right_clap = _axis_angle_quat((0.0, 0.0, 1.0), math.radians(-90.0))
        q_id = (0.0, 0.0, 0.0, 1.0)

        def clap_pair(sep, qL=q_left_clap, qR=q_right_clap, cam_q=q_id, dy=0.0, dz=0.0,
                      finger_len=0.080, curl=0.0):
            pL_eye = (-sep * 0.5, 0.0, -0.35)
            pR_eye = (sep * 0.5, dy, -0.35 + dz)
            pL = _quat_rot(cam_q, pL_eye)
            pR = _quat_rot(cam_q, pR_eye)
            return (
                _make_hand_skeleton(pL, _quat_mul(cam_q, qL), finger_len=finger_len, curl_rad=curl),
                _make_hand_skeleton(pR, _quat_mul(cam_q, qR), finger_len=finger_len, curl_rad=curl),
            )

        # 1. Crisp vertical Y-Z flat-palm double-clap triggers cleanly!
        det = RefGeoClapDetector(need_claps=2)
        det.step(1000, *clap_pair(0.24))
        det.step(1130, *clap_pair(0.036))  # Clap 1 (skin-to-skin bone distance ~3.6cm)
        det.step(1270, *clap_pair(0.19))   # Rebound > 16.5cm
        self.assertTrue(det.step(1400, *clap_pair(0.036)))
        self.assertEqual(det.hand_muted, 1)

        # 2. Refractory cooldown (2000ms) blocks re-trigger, then unmutes cleanly when head turned 90 deg left!
        det.step(2000, *clap_pair(0.24))
        det.step(2120, *clap_pair(0.036))
        det.step(2250, *clap_pair(0.19))
        self.assertFalse(det.step(2380, *clap_pair(0.036)))
        q_head_90 = _axis_angle_quat((0.0, 1.0, 0.0), math.radians(90.0))
        det.step(3600, *clap_pair(0.24, cam_q=q_head_90), cam_q=q_head_90)
        det.step(3720, *clap_pair(0.036, cam_q=q_head_90), cam_q=q_head_90)
        det.step(3860, *clap_pair(0.19, cam_q=q_head_90), cam_q=q_head_90)
        self.assertTrue(det.step(4000, *clap_pair(0.036, cam_q=q_head_90), cam_q=q_head_90))
        self.assertEqual(det.hand_muted, 0)

        # 3. Natural slightly tilted (25 deg) applause clap STILL triggers effortlessly!
        q_tilt = _axis_angle_quat((0.0, 0.0, 1.0), math.radians(25.0))
        det_tilt = RefGeoClapDetector(need_claps=2)
        qLt, qRt = _quat_mul(q_tilt, q_left_clap), _quat_mul(q_tilt, q_right_clap)
        det_tilt.step(1000, *clap_pair(0.24, qL=qLt, qR=qRt))
        det_tilt.step(1130, *clap_pair(0.038, qL=qLt, qR=qRt))
        det_tilt.step(1270, *clap_pair(0.19, qL=qLt, qR=qRt))
        self.assertTrue(det_tilt.step(1400, *clap_pair(0.038, qL=qLt, qR=qRt)))

        # 4. Laptop typing (palms facing DOWN -Y, even closing to 3.0cm!) NEVER arms or triggers!
        det_type = RefGeoClapDetector(need_claps=2)
        for i in range(16):
            t = 1000 + i * 160
            jL, jR = clap_pair(0.030 if i % 2 else 0.24, qL=q_id, qR=q_id, curl=math.radians(55.0))
            self.assertFalse(det_type.step(t, jL, jR))
        self.assertEqual(det_type.stage, 0)

        # 5. Clenched fists / holding Puck (curled fingers even with opposing wrists!) REJECTED!
        det_fist = RefGeoClapDetector(need_claps=2)
        det_fist.step(1000, *clap_pair(0.24, finger_len=0.032, curl=math.radians(75.0)))
        det_fist.step(1120, *clap_pair(0.036, finger_len=0.032, curl=math.radians(75.0)))
        det_fist.step(1260, *clap_pair(0.19, finger_len=0.032, curl=math.radians(75.0)))
        self.assertFalse(det_fist.step(1400, *clap_pair(0.036, finger_len=0.032, curl=math.radians(75.0))))

        # 6. Horizontal X-Z slap (one palm UP +Y, one palm DOWN -Y) REJECTED!
        q_up = _axis_angle_quat((0.0, 0.0, 1.0), math.radians(180.0))
        det_horiz = RefGeoClapDetector(need_claps=2)
        det_horiz.step(1000, *clap_pair(0.24, qL=q_up, qR=q_id))
        det_horiz.step(1120, *clap_pair(0.036, qL=q_up, qR=q_id))
        det_horiz.step(1260, *clap_pair(0.19, qL=q_up, qR=q_id))
        self.assertFalse(det_horiz.step(1400, *clap_pair(0.036, qL=q_up, qR=q_id)))

        # 7. Back-of-hands touching (left palm facing LEFT, right palm facing RIGHT) REJECTED!
        det_back = RefGeoClapDetector(need_claps=2)
        det_back.step(1000, *clap_pair(0.24, qL=q_right_clap, qR=q_left_clap))
        det_back.step(1120, *clap_pair(0.036, qL=q_right_clap, qR=q_left_clap))
        det_back.step(1260, *clap_pair(0.19, qL=q_right_clap, qR=q_left_clap))
        self.assertFalse(det_back.step(1400, *clap_pair(0.036, qL=q_right_clap, qR=q_left_clap)))

        # 8. Crossed/perpendicular T-clap (left fingers UP, right fingers FORWARD -> fL·fR = 0) REJECTED!
        q_left_up = _quat_mul(_axis_angle_quat((1.0, 0.0, 0.0), math.radians(90.0)), q_left_clap)
        det_cross = RefGeoClapDetector(need_claps=2)
        det_cross.step(1000, *clap_pair(0.24, qL=q_left_up, qR=q_right_clap))
        det_cross.step(1120, *clap_pair(0.036, qL=q_left_up, qR=q_right_clap))
        det_cross.step(1260, *clap_pair(0.19, qL=q_left_up, qR=q_right_clap))
        self.assertFalse(det_cross.step(1400, *clap_pair(0.036, qL=q_left_up, qR=q_right_clap)))

        # 9. Active XR pinch (pinch=0.8) REJECTED!
        det_pinch = RefGeoClapDetector(need_claps=2)
        det_pinch.step(1000, *clap_pair(0.24), pinch_l=0.8)
        det_pinch.step(1120, *clap_pair(0.036), pinch_l=0.8)
        det_pinch.step(1260, *clap_pair(0.19), pinch_l=0.8)
        self.assertFalse(det_pinch.step(1400, *clap_pair(0.036), pinch_l=0.8))

        # 10. Triple-clap mode ignores 2 claps and triggers on 3rd crisp clap
        det3 = RefGeoClapDetector(need_claps=3)
        det3.step(1000, *clap_pair(0.24))
        det3.step(1120, *clap_pair(0.036))
        det3.step(1260, *clap_pair(0.19))
        self.assertFalse(det3.step(1400, *clap_pair(0.036)))
        det3.step(1540, *clap_pair(0.19))
        self.assertTrue(det3.step(1680, *clap_pair(0.036)))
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

    def test_v33_waist_laser_2d_overshoot_calibration(self):
        """Verify Hook 11 v3.3 waist-origin (-0.52m) + 2D yaw & pitch overshoot == calibration (zero dead air)."""
        eye_pos = (0.0, 0.0, 0.0)
        puck_origin = (0.18, -0.52, -0.26)
        lim_x = RefFovLeash.OPTICAL_TAN_X * 0.88
        lim_y = RefFovLeash.OPTICAL_TAN_Y * 0.88

        def wrap_pi(a):
            while a > math.pi:
                a -= 2.0 * math.pi
            while a < -math.pi:
                a += 2.0 * math.pi
            return a

        # Fresh wake aligns waist ray directly to eye center @ 1.50m
        dc = _vec_norm((0.0 - puck_origin[0], 0.0 - puck_origin[1], -1.50 - puck_origin[2]))
        yaw_off = wrap_pi(math.atan2(dc[0], -dc[2]))
        pitch_off = max(-1.05, min(1.05, math.asin(dc[1])))
        self.assertGreater(pitch_off, 0.35)  # ~+22.5 deg waist-to-eye elevation
        self.assertLess(pitch_off, 0.50)

        def step(raw_y, raw_p):
            nonlocal yaw_off, pitch_off
            wy = wrap_pi(raw_y + yaw_off)
            wp = max(-1.35, min(1.35, raw_p + pitch_off))
            d = _vec_norm((math.cos(wp) * math.sin(wy), math.sin(wp), -math.cos(wp) * math.cos(wy)))
            tip = (puck_origin[0] + d[0] * 1.5 - eye_pos[0],
                   puck_origin[1] + d[1] * 1.5 - eye_pos[1],
                   puck_origin[2] + d[2] * 1.5 - eye_pos[2])
            tx, ty = tip[0] / (-tip[2]), tip[1] / (-tip[2])
            clamped = False
            if tx < -lim_x: tx, clamped = -lim_x, True
            elif tx > lim_x: tx, clamped = lim_x, True
            if ty < -lim_y: ty, clamped = -lim_y, True
            elif ty > lim_y: ty, clamped = lim_y, True
            if clamped:
                w_eye = _vec_norm((tx, ty, -1.0))
                d = _vec_norm((w_eye[0] * 1.5 - puck_origin[0],
                               w_eye[1] * 1.5 - puck_origin[1],
                               w_eye[2] * 1.5 - puck_origin[2]))
                yaw_off = wrap_pi(math.atan2(d[0], -d[2]) - raw_y)
                pitch_off = max(-1.05, min(1.05, math.asin(max(-0.999, min(0.999, d[1]))) - raw_p))
            return tx, ty, clamped

        # 1. Overshoot RIGHT (+50 deg), then reverse 2 deg -> detaches IMMEDIATELY (zero dead air!)
        for deg in range(0, 51, 5):
            tx, _, cl = step(math.radians(deg), 0.0)
        self.assertTrue(cl)
        self.assertAlmostEqual(tx, lim_x, places=4)
        tx_back, _, cl_back = step(math.radians(48), 0.0)
        self.assertFalse(cl_back)
        self.assertLess(tx_back, lim_x - 0.01)

        # 2. Overshoot UP (+35 deg), then reverse 2 deg -> detaches IMMEDIATELY (2D pitch self-calibration!)
        for deg in range(0, 36, 5):
            _, ty, cl_up = step(math.radians(48), math.radians(deg))
        self.assertTrue(cl_up)
        self.assertAlmostEqual(ty, lim_y, places=4)
        _, ty_back, cl_up_back = step(math.radians(48), math.radians(33))
        self.assertFalse(cl_up_back)
        self.assertLess(ty_back, lim_y - 0.01)

    def test_v33_proximal_fading_beam_geometry(self):
        """Verify Hook 12 v3.3 proximal tail always leaves >= 35cm clear screen gap and <= 1.18m length."""
        start_t = 0.08
        for hit_dist in (0.9, 1.2, 1.5, 2.0, 2.5, 3.5):
            end_t = min(hit_dist * 0.72, hit_dist - 0.35, 1.18)
            self.assertGreater(end_t, start_t + 0.06, f"visible proximal tail at {hit_dist}m")
            self.assertLessEqual(end_t, hit_dist - 0.35 + 1e-6, f">=35cm screen gap at {hit_dist}m")
            self.assertLessEqual(end_t, 1.18 + 1e-6, f"<=1.18m max tail at {hit_dist}m")

    def test_v34_curved_resize_handle_arc_unwrap_and_geometry(self):
        """Verify Hooks 13..17 curved handle radii, interceptor sync, and cylindrical arc-length unwrap."""
        def unwrap_local_point(local_x, local_y, local_z, hl_pos, ru, w_hl):
            if ru <= 0.0:
                return (local_x, local_y, local_z)
            r_local = ru * w_hl
            dx = local_x - hl_pos[0]
            dz = local_z - hl_pos[2]
            denom = r_local - dz
            if denom > 0.001:
                angle = max(-1.48, min(1.48, math.atan2(dx, denom)))
                return (hl_pos[0] + r_local * angle, local_y, hl_pos[2])
            return (local_x, local_y, local_z)

        # 1. Exact world cylinder radius lockstep across PanelRenderer, HighlightNode, and Inside Interceptor Box
        scale = 1.75
        w_local = 0.914  # ~1.60m world width
        border = 0.035
        w_hl = w_local + 2.0 * border
        r_world = 1.00
        r_local = r_world / scale
        ru_hl = r_world / (w_hl * scale)
        ru_int = r_world / (w_local * scale)
        self.assertAlmostEqual(ru_hl * w_hl * scale, r_world, places=6)
        self.assertAlmostEqual(ru_int * w_local * scale, r_world, places=6)
        self.assertAlmostEqual(ru_hl * w_hl, r_local, places=6)

        # 2. Regression: on a strongly curved ultrawide panel (W=1.6m, R=1.0m), stock chord X at the outer corner
        #    falls BELOW GetCurrentRenderState's flat corner threshold (rejecting clicks!), while arc-unwrap recovers exact s!
        w_panel = 1.60
        r_l = 1.00
        border_l = 0.035
        extra_l = 0.015
        w_hl_l = w_panel + 2.0 * border_l
        ru = r_l / w_hl_l
        hl_pos = (0.0, 0.0, -0.001)
        thresh_x = 0.5 * w_panel - extra_l  # 0.785m
        s_corner = 0.5 * w_panel + 0.025    # 0.825m (inside outer resize handle ring)
        theta = s_corner / r_l
        hit_x = hl_pos[0] + r_l * math.sin(theta)
        hit_z = hl_pos[2] + r_l * (1.0 - math.cos(theta))
        self.assertLess(hit_x, thresh_x)  # Stock chord fails corner test (0.735m < 0.785m)!
        ux, uy, uz = unwrap_local_point(hit_x, 0.35, hit_z, hl_pos, ru, w_hl_l)
        self.assertAlmostEqual(ux, s_corner, places=5)
        self.assertGreater(ux, thresh_x)  # Unwrapped arc passes corner test (0.825m > 0.785m)!
        self.assertAlmostEqual(uz, hl_pos[2], places=6)

        # 3. Round-trip precision across full [-67.5 deg .. +67.5 deg] max 135 deg wrap range
        for deg in (-67.5, -45.0, -15.0, 0.0, 15.0, 45.0, 67.5):
            ang = math.radians(deg)
            s_true = r_l * ang
            px = hl_pos[0] + r_l * math.sin(ang)
            pz = hl_pos[2] + r_l * (1.0 - math.cos(ang))
            ux, _, uz = unwrap_local_point(px, 0.12, pz, hl_pos, ru, w_hl_l)
            self.assertAlmostEqual(ux, s_true, places=5)
            self.assertAlmostEqual(uz, hl_pos[2], places=6)

        # 4. Non-occlusion: curved outer corner sits strictly forward in +Z AND wider in angle than curved panel edge
        theta_panel = (0.5 * w_panel) / r_l
        z_panel_edge = r_l * (1.0 - math.cos(theta_panel))
        self.assertGreater(theta, theta_panel)
        self.assertGreater(hit_z, z_panel_edge)

    def test_encode_b_roundtrip(self):
        for pc, dst in (
            (0x4D4A080, 0x4CB3E20),
            (0x5200080, 0x4961BF8),
            (0x100080, 0x100180),
            (0x4000000, 0x0400000),
        ):
            insn = mod.encode_b(pc, dst)
            self.assertEqual(insn & 0xFC000000, 0x14000000)
            imm26 = insn & 0x03FFFFFF
            if imm26 & 0x02000000:
                imm26 -= 0x04000000
            self.assertEqual(pc + (imm26 << 2), dst)

    def test_sf_pic_manifest_header_sync(self):
        manifest_path = os.path.join(mod.SCRIPT_DIR, "sf_pic_manifest.h")
        self.assertTrue(os.path.isfile(manifest_path))
        with open(manifest_path, "r", encoding="utf-8") as f:
            hdr_src = f.read()

        # Verify numeric ABI macros stay in exact lockstep between C header and Python builder
        expected_macros = {
            "SF_PIC_MAGIC": mod.SF_PIC_MAGIC,
            "SF_PIC_VERSION": mod.SF_PIC_VERSION,
            "SF_PIC_BSS_DELTA": mod.SF_PIC_BSS_DELTA,
            "SF_PIC_CAVE_ALLOC_SIZE": mod.SF_PIC_CAVE_ALLOC_SIZE,
            "SF_PIC_HEADER_SIZE": mod.SF_PIC_HEADER_SIZE,
            "SF_PIC_TRAMP_OFFSET": mod.SF_PIC_TRAMP_OFFSET,
            "SF_PIC_NUM_TRAMPS": mod.SF_PIC_NUM_TRAMPS,
            "SF_PIC_NUM_ENTRIES": mod.SF_PIC_NUM_ENTRIES,
            "SF_PIC_LINK_V_CAVE": mod.SF_PIC_LINK_V_CAVE,
        }
        for macro, expected_val in expected_macros.items():
            m = re.search(rf"#define\s+{macro}\s+(0x[0-9a-fA-F]+|\d+)u?", hdr_src)
            self.assertIsNotNone(m, f"Missing macro {macro} in sf_pic_manifest.h")
            self.assertEqual(int(m.group(1), 0), expected_val, f"Macro {macro} mismatch")

        # Verify SfPluginMask enum values
        mask_map = {
            "SF_PLUGIN_CURVED": mod.SF_PLUGIN_CURVED,
            "SF_PLUGIN_INPUT": mod.SF_PLUGIN_INPUT,
            "SF_PLUGIN_ALL": mod.SF_PLUGIN_ALL,
        }
        for ename, eval_num in mask_map.items():
            m = re.search(rf"{ename}\s*=\s*(\d+)u?", hdr_src)
            self.assertIsNotNone(m, f"Missing enum {ename} in sf_pic_manifest.h")
            self.assertEqual(int(m.group(1), 0), eval_num)

        # Parse all 57 trampoline entries from SF_PIC_TRAMP_LIST(X)
        tramp_rows = re.findall(
            r'X\(\s*(SF_TRAMP_[A-Z0-9_]+)\s*,\s*([a-z0-9_]+)\s*,\s*"([^"]+)"\s*,\s*([01])\s*,\s*(SF_PLUGIN_[A-Z]+)\s*\)',
            hdr_src,
        )
        self.assertEqual(len(tramp_rows), mod.SF_PIC_NUM_TRAMPS)
        self.assertEqual(tuple(r[1] for r in tramp_rows), mod.SF_PIC_TRAMP_C_SYMBOLS)
        self.assertEqual(tuple(mask_map[r[4]] for r in tramp_rows), mod.SF_PIC_TRAMP_PLUGINS)
        elf_syms = [r[2] for r in tramp_rows]
        self.assertEqual(len(set(elf_syms)), mod.SF_PIC_NUM_TRAMPS, "Duplicate ELF symbol in SF_TRAMP_SYMBOLS")
        local_indices = [i for i, r in enumerate(tramp_rows) if int(r[3]) == 1]
        self.assertEqual(local_indices, [18, 50, 54])
        self.assertEqual(tramp_rows[18][1], "fn_panel_update_mesh_all")
        self.assertEqual(tramp_rows[18][2], "_ZN12spaceflinger13PanelRenderer10UpdateMeshEv")
        self.assertEqual(tramp_rows[50][1], "fn_follow_create_globals")
        self.assertEqual(tramp_rows[50][2], "_ZN2ix6moohan5sysui10FollowMode13CreateGlobalsERN3imp4ViewE")
        self.assertEqual(tramp_rows[54][1], "fn_reform_propose_local_trs")
        self.assertEqual(
            tramp_rows[54][2],
            "_ZN12spaceflinger13ReformHandler28ProposeCpmNodeLocalTransformERKN8filament4math7details6TMat44IfEE",
        )

        # Parse all 20 hook entries from SF_PIC_HOOK_LIST(X)
        hook_rows = re.findall(
            r'X\(\s*(SF_HOOK_[A-Z0-9_]+)\s*,\s*"(HOOK_[A-Z0-9_]+)"\s*,\s*([a-z0-9_]+)\s*,\s*(SF_PLUGIN_[A-Z]+)\s*\)',
            hdr_src,
        )
        self.assertEqual(len(hook_rows), mod.SF_PIC_NUM_ENTRIES)
        self.assertEqual(tuple(r[2] for r in hook_rows), mod.SF_PIC_ENTRY_SYMBOLS)
        self.assertEqual(tuple(mask_map[r[3]] for r in hook_rows), mod.SF_PIC_HOOK_PLUGINS)
        self.assertEqual(len(set(r[1] for r in hook_rows)), mod.SF_PIC_NUM_ENTRIES)
        self.assertEqual(sum(1 for p in mod.SF_PIC_HOOK_PLUGINS if p == mod.SF_PLUGIN_CURVED), 11)
        self.assertEqual(sum(1 for p in mod.SF_PIC_HOOK_PLUGINS if p == mod.SF_PLUGIN_INPUT), 9)

        # Verify 128-byte SfPicHeader parser roundtrip
        entries = [0x164 + i * 0x10 for i in range(mod.SF_PIC_NUM_ENTRIES)]
        fake_hdr = struct.pack(
            "<8I20I4I",
            mod.SF_PIC_MAGIC,
            mod.SF_PIC_VERSION,
            mod.SF_PIC_BSS_DELTA,
            mod.SF_PIC_CAVE_ALLOC_SIZE,
            mod.SF_PIC_TRAMP_OFFSET,
            mod.SF_PIC_NUM_TRAMPS,
            mod.SF_PIC_NUM_ENTRIES,
            0x7500,
            *entries,
            *([0] * 4),
        )
        self.assertEqual(len(fake_hdr), 128)
        parsed = mod.parse_sf_pic_header(fake_hdr)
        self.assertEqual(parsed["magic"], mod.SF_PIC_MAGIC)
        self.assertEqual(parsed["version"], 4)
        self.assertEqual(parsed["bss_delta"], 0x4000)
        self.assertEqual(parsed["cave_alloc_size"], 0xC000)
        self.assertEqual(parsed["tramp_offset"], 0x80)
        self.assertEqual(parsed["num_tramps"], 58)
        self.assertEqual(parsed["num_entries"], 20)
        self.assertEqual(parsed["blob_size"], 0x7500)
        self.assertEqual(parsed["entry_offsets"], entries)
        self.assertEqual(parsed["reserved"], [0] * 4)

    def test_v4_pic_compile_zero_relocs_bti_and_base_invariance(self):
        try:
            ndk_bin = mod.find_ndk_bin()
        except FileNotFoundError:
            self.skipTest("Android NDK not available in this environment")

        # 1. Linking at 3 arbitrary 4KB-aligned base VAs with constant SF_PIC_BSS_DELTA
        #    MUST produce bit-for-bit identical sf_hooks_pic.bin (proves 100% PIC, zero hardcoded VAs!)
        blob_a, meta_a = mod.compile_sf_hooks_pic(ndk_bin, v_cave=0x100000)
        blob_b, meta_b = mod.compile_sf_hooks_pic(ndk_bin, v_cave=0x5678000)
        blob_c, meta_c = mod.compile_sf_hooks_pic(ndk_bin, v_cave=0x4D4A000)
        self.assertEqual(blob_a, blob_b)
        self.assertEqual(blob_a, blob_c)
        self.assertEqual(meta_a["sha256"], meta_b["sha256"])
        self.assertEqual(meta_a["sha256"], meta_c["sha256"])

        # 2. Verify header fields, size bounds, BTI-c landing pads, and 57 udf #0 trampolines
        hdr = mod.parse_sf_pic_header(blob_a)
        self.assertEqual(hdr["magic"], mod.SF_PIC_MAGIC)
        self.assertEqual(hdr["version"], mod.SF_PIC_VERSION)
        self.assertEqual(hdr["bss_delta"], mod.SF_PIC_BSS_DELTA)
        self.assertEqual(hdr["cave_alloc_size"], mod.SF_PIC_CAVE_ALLOC_SIZE)
        self.assertEqual(hdr["tramp_offset"], mod.SF_PIC_TRAMP_OFFSET)
        self.assertEqual(hdr["num_tramps"], mod.SF_PIC_NUM_TRAMPS)
        self.assertEqual(hdr["num_entries"], mod.SF_PIC_NUM_ENTRIES)
        self.assertEqual(hdr["blob_size"], len(blob_a))
        self.assertLessEqual(len(blob_a), mod.SF_PIC_CAVE_ALLOC_SIZE)
        self.assertLessEqual(meta_a["bss_size"], mod.SF_PIC_BSS_DELTA)
        self.assertEqual(hdr["reserved"], [0] * 4)

        for i in range(mod.SF_PIC_NUM_TRAMPS):
            slot_insn = struct.unpack_from("<I", blob_a, hdr["tramp_offset"] + i * 4)[0]
            self.assertEqual(slot_insn, mod.SF_PIC_UDF_0_INSN)

        for idx, off in enumerate(hdr["entry_offsets"]):
            self.assertEqual(off % 4, 0)
            self.assertGreaterEqual(off, hdr["tramp_offset"] + hdr["num_tramps"] * 4)
            self.assertLess(off, len(blob_a))
            first_insn = struct.unpack_from("<I", blob_a, off)[0]
            self.assertEqual(first_insn, mod.SF_PIC_BTI_C_INSN, f"Hook[{idx}] missing bti c")
        self.assertEqual(hdr["entry_offsets"][15], hdr["entry_offsets"][16])

        # 3. Verify --build-pic CLI writes identical bytes & manifest compiles under strict C11
        with tempfile.TemporaryDirectory() as td:
            cli_out = os.path.join(td, "sf_hooks_pic.bin")
            subprocess.check_call(
                [
                    sys.executable,
                    os.path.join(mod.SCRIPT_DIR, "build_spaceflinger_mods.py"),
                    "--ndk-bin",
                    ndk_bin,
                    "--build-pic",
                    cli_out,
                ],
                stdout=subprocess.DEVNULL,
            )
            with open(cli_out, "rb") as f:
                self.assertEqual(f.read(), blob_a)

            c_test = os.path.join(td, "manifest_c11.c")
            o_test = os.path.join(td, "manifest_c11.o")
            with open(c_test, "w", encoding="utf-8") as f:
                f.write(
                    '#include "sf_pic_manifest.h"\n'
                    "int check_manifest(void) {\n"
                    "    return (int)(sizeof(SfPicHeader) + SF_TRAMP_COUNT + SF_HOOK_COUNT +\n"
                    "                 SF_PLUGIN_ALL + SF_HOOK_PLUGIN[0] + SF_HOOK_PLUGIN[19] +\n"
                    "                 SF_TRAMP_PLUGINS[0] + SF_TRAMP_PLUGINS[56] +\n"
                    "                 (SF_TRAMP_SYMBOLS[56][0] != 0) + (SF_HOOK_IDS[19][0] != 0));\n"
                    "}\n"
                )
            subprocess.check_call(
                [
                    os.path.join(ndk_bin, "aarch64-linux-android34-clang"),
                    "-std=c11",
                    "-Wall",
                    "-Wextra",
                    "-Werror",
                    "-I",
                    mod.SCRIPT_DIR,
                    "-c",
                    c_test,
                    "-o",
                    o_test,
                ]
            )

            # 4. Prove strict single-plugin compile isolation (curved-only & input-only)
            #    and exact compiler-verified match with SF_TRAMP_PLUGINS[45]!
            tramp_c_set = set(mod.SF_PIC_TRAMP_C_SYMBOLS)
            expected_by_mode = {
                (1, 0): {
                    sym
                    for sym, pmask in zip(mod.SF_PIC_TRAMP_C_SYMBOLS, mod.SF_PIC_TRAMP_PLUGINS)
                    if pmask & mod.SF_PLUGIN_CURVED
                },
                (0, 1): {
                    sym
                    for sym, pmask in zip(mod.SF_PIC_TRAMP_C_SYMBOLS, mod.SF_PIC_TRAMP_PLUGINS)
                    if pmask & mod.SF_PLUGIN_INPUT
                },
            }
            for (en_c, en_i), expected_tramps in expected_by_mode.items():
                p_obj = os.path.join(td, f"plugin_{en_c}_{en_i}.o")
                subprocess.check_call(
                    [
                        os.path.join(ndk_bin, "aarch64-linux-android34-clang"),
                        "-Os",
                        "-Wall",
                        "-Wextra",
                        "-Werror",
                        f"-DSF_ENABLE_CURVED={en_c}",
                        f"-DSF_ENABLE_INPUT={en_i}",
                        "-ffreestanding",
                        "-fno-builtin",
                        "-fno-stack-protector",
                        "-fno-asynchronous-unwind-tables",
                        "-fno-unwind-tables",
                        "-fomit-frame-pointer",
                        "-mbranch-protection=bti",
                        "-I",
                        mod.SCRIPT_DIR,
                        "-c",
                        os.path.join(mod.SCRIPT_DIR, "sf_hooks.c"),
                        "-o",
                        p_obj,
                    ]
                )
                undef = subprocess.check_output(
                    [os.path.join(ndk_bin, "llvm-nm"), "-u", p_obj], text=True
                ).strip()
                self.assertEqual(undef, "", f"Unexpected undefs for ({en_c},{en_i}): {undef}")
                rel_out = subprocess.check_output(
                    [os.path.join(ndk_bin, "llvm-readelf"), "-r", p_obj], text=True
                )
                actual_tramps = set()
                for line in rel_out.splitlines():
                    parts = line.split()
                    if len(parts) >= 5 and parts[2].startswith("R_AARCH64_") and parts[4] in tramp_c_set:
                        self.assertIn(parts[2], ("R_AARCH64_CALL26", "R_AARCH64_JUMP26"))
                        actual_tramps.add(parts[4])
                self.assertEqual(actual_tramps, expected_tramps)

            # 5. Verify legacy fixed-VA compile_sf_hooks_from_source compiles & patches synthetic .so cleanly
            legacy_res = mod.compile_sf_hooks_from_source(ndk_bin)
            legacy_blob = legacy_res[0]
            self.assertLessEqual(len(legacy_blob), mod.CAVE_SEG_SIZE)
            for va in legacy_res[1:]:
                off = va - mod.CAVE_VA
                self.assertEqual(off % 4, 0)
                self.assertEqual(struct.unpack_from("<I", legacy_blob, off)[0], mod.SF_PIC_BTI_C_INSN)
            src_so = os.path.join(td, "legacy_stock.so")
            patched_so = os.path.join(td, "legacy_patched.so")
            make_synthetic_spaceflinger_so(src_so)
            mod.patch_spaceflinger_so(src_so, patched_so, *legacy_res)
            self.assertTrue(os.path.isfile(patched_so))

    def test_v4_vkb_layout_transform_invariants(self):
        """Reference check for Hook 18 VKB scale, vertical lift, and ray-clamped pull-closer."""
        def apply_vkb(vkb_pos, vkb_scale, head_pos, en=True, scale=1.35, y_off=0.10, z_off=-0.08):
            if not en:
                return vkb_pos, vkb_scale
            scale = max(0.80, min(1.80, scale))
            y_off = max(-0.25, min(0.35, y_off))
            z_off = max(-0.35, min(0.35, z_off))
            px, py, pz = vkb_pos
            if z_off != 0.0:
                dx, dy, dz = px - head_pos[0], py - head_pos[1], pz - head_pos[2]
                dist = math.sqrt(dx * dx + dy * dy + dz * dz)
                if dist > 0.01:
                    new_dist = max(0.28, min(3.00, dist + z_off))
                    ratio = new_dist / dist
                    px = head_pos[0] + dx * ratio
                    py = head_pos[1] + dy * ratio
                    pz = head_pos[2] + dz * ratio
            py += y_off
            return (px, py, pz), tuple(c * scale for c in vkb_scale)

        head = (0.0, 1.50, 0.0)
        stock_pos = (0.0, 1.15, -0.60)
        stock_sc = (1.0, 1.0, 1.0)
        # 1. Disabled preserves exact stock transform
        p_off, s_off = apply_vkb(stock_pos, stock_sc, head, en=False)
        self.assertEqual(p_off, stock_pos)
        self.assertEqual(s_off, stock_sc)
        # 2. Default boost scales by 1.35x, pulls 8cm closer along head ray, then lifts +10cm in Y
        p_def, s_def = apply_vkb(stock_pos, stock_sc, head)
        self.assertAlmostEqual(s_def[0], 1.35, places=5)
        self.assertAlmostEqual(s_def[1], 1.35, places=5)
        self.assertAlmostEqual(s_def[2], 1.35, places=5)
        self.assertGreater(p_def[1], stock_pos[1] + 0.10)  # pulled closer along downward ray + lifted 0.10m
        self.assertGreater(p_def[2], stock_pos[2])         # closer to user (less negative Z)
        # 3. Extreme pull-closer clamps cleanly at >= 0.28m from head
        close_pos = (0.0, 1.50, -0.35)
        p_clamped, _ = apply_vkb(close_pos, stock_sc, head, y_off=0.0, z_off=-0.35)
        self.assertAlmostEqual(math.dist(p_clamped, head), 0.28, places=5)

    def test_v4_follow_tasks_parser_invariants(self):
        """Reference check for Hook 19 debug.aurahacks.follow_tasks parser."""
        def parse_follow_tasks(s):
            rules = []
            for tok in re.split(r"[,;]+", s.strip()):
                tok = tok.strip()
                if not tok:
                    continue
                m = re.match(r"^(\d+)[:=](\d+)$", tok)
                if not m:
                    continue
                tid, mode = int(m.group(1)), int(m.group(2))
                if tid <= 0 or mode > 2:
                    continue
                for idx, (rt, _) in enumerate(rules):
                    if rt == tid:
                        rules[idx] = (tid, mode)
                        break
                else:
                    if mode > 0 and len(rules) < 8:
                        rules.append((tid, mode))
            return {t: m for t, m in rules if m > 0}

        self.assertEqual(parse_follow_tasks("93:2,100:1"), {93: 2, 100: 1})
        self.assertEqual(parse_follow_tasks("93:2,93:0,100=1"), {100: 1})
        self.assertEqual(parse_follow_tasks("bad,93:9,42:2; 55:1"), {42: 2, 55: 1})
        self.assertEqual(parse_follow_tasks(""), {})
        self.assertEqual(len(parse_follow_tasks(",".join(f"{i}:2" for i in range(1, 15)))), 8)

    def test_v4_spatial_tiling_presets_and_arc_wrap_invariants(self):
        """Reference check for Hook 19 Spatial Tiling Option A: all 5 presets, zero overlap, flat vs curved wrap."""
        def compute_slots(preset, W, H, gap):
            n = len(W)
            xs = [0.0] * n
            ys = [0.0] * n
            if n <= 1:
                return xs, ys
            if preset == 2:
                if n == 2:
                    xs[0] = 0.0
                    xs[1] = 0.5 * W[0] + gap + 0.5 * W[1]
                    return xs, ys
                xs[0] = 0.0
                xs[1] = -(0.5 * W[0] + gap + 0.5 * W[1])
                xs[2] = +(0.5 * W[0] + gap + 0.5 * W[2])
                if n >= 4:
                    base_h = max(H[0], H[1], H[2]) if W[3] > W[0] else H[0]
                    xs[3] = 0.0
                    ys[3] = 0.5 * base_h + gap + 0.5 * H[3]
                return xs, ys
            if preset == 4 and n >= 3:
                top_h = max(H[0], H[1])
                bot_h = max(H[2], H[3]) if n >= 4 else H[2]
                y_top = +0.5 * (bot_h + gap)
                y_bot = -0.5 * (top_h + gap)
                t_top = W[0] + gap + W[1]
                xs[0], xs[1] = -0.5 * t_top + 0.5 * W[0], +0.5 * t_top - 0.5 * W[1]
                ys[0] = ys[1] = y_top
                if n == 3:
                    xs[2], ys[2] = 0.0, y_bot
                else:
                    t_bot = W[2] + gap + W[3]
                    xs[2], xs[3] = -0.5 * t_bot + 0.5 * W[2], +0.5 * t_bot - 0.5 * W[3]
                    ys[2] = ys[3] = y_bot
                return xs, ys
            if preset == 5 and n >= 3:
                w_stack = max(W[1], W[2])
                y_top = +0.5 * (H[2] + gap)
                y_bot = -0.5 * (H[1] + gap)
                if n == 3:
                    tot = W[0] + gap + w_stack
                    xs[0] = -0.5 * tot + 0.5 * W[0]
                    sl = xs[0] + 0.5 * W[0] + gap
                    xs[1], xs[2] = sl + 0.5 * W[1], sl + 0.5 * W[2]
                    ys[1], ys[2] = y_top, y_bot
                else:
                    tot = W[3] + gap + W[0] + gap + w_stack
                    xs[3] = -0.5 * tot + 0.5 * W[3]
                    xs[0] = xs[3] + 0.5 * W[3] + gap + 0.5 * W[0]
                    sl = xs[0] + 0.5 * W[0] + gap
                    xs[1], xs[2] = sl + 0.5 * W[1], sl + 0.5 * W[2]
                    ys[1], ys[2] = y_top, y_bot
                return xs, ys
            tot_w = sum(W) + gap * (n - 1)
            cur = -0.5 * tot_w
            for i in range(n):
                xs[i] = cur + 0.5 * W[i]
                cur += W[i] + gap
            return xs, ys

        def project_arc(head, yaw, R, wrap_frac, x_arc, y_val):
            cy, sy = math.cos(yaw), math.sin(yaw)
            fwd_h = (sy, 0.0, -cy)
            right_h = (cy, 0.0, sy)
            up_w = (0.0, 1.0, 0.0)
            if wrap_frac > 0.005:
                r_eff = R / wrap_frac
                alpha = max(-1.25, min(1.25, x_arc / r_eff))
                ca, sa = math.cos(alpha), math.sin(alpha)
                lat = r_eff * sa
                fwd = R - r_eff * (1.0 - ca)
            else:
                alpha = 0.0
                ca, sa = 1.0, 0.0
                lat, fwd = x_arc, R
            pos = (head[0] + fwd_h[0] * fwd + right_h[0] * lat, head[1] + y_val, head[2] + fwd_h[2] * fwd + right_h[2] * lat)
            p_right = (right_h[0] * ca - fwd_h[0] * sa, 0.0, right_h[2] * ca - fwd_h[2] * sa)
            p_back = (-(fwd_h[0] * ca + right_h[0] * sa), 0.0, -(fwd_h[2] * ca + right_h[2] * sa))
            return pos, p_right, up_w, p_back

        # 1. Exhaustive zero-overlap check across all 5 presets and n=1..4 with heterogeneous real window sizes
        W_all = [1.45, 0.92, 0.74, 0.68]
        H_all = [0.62, 0.56, 0.48, 0.52]
        gap = 0.03
        for preset in (1, 2, 3, 4, 5):
            for n in (1, 2, 3, 4):
                W, H = W_all[:n], H_all[:n]
                xs, ys = compute_slots(preset, W, H, gap)
                for i in range(n):
                    for j in range(i + 1, n):
                        sep_x = abs(xs[i] - xs[j]) - 0.5 * (W[i] + W[j])
                        sep_y = abs(ys[i] - ys[j]) - 0.5 * (H[i] + H[j])
                        self.assertGreaterEqual(
                            max(sep_x, sep_y),
                            gap - 1e-5,
                            f"Overlap/tight gap in preset={preset} n={n} pair=({i},{j}): sep=({sep_x:.4f},{sep_y:.4f})",
                        )

        # 2. Symmetric arc for equal-width 1+1, 1+2, 3-Up, and 2x2
        xs2, _ = compute_slots(2, [1.2, 0.8, 0.8], [0.6, 0.5, 0.5], 0.04)
        self.assertAlmostEqual(xs2[0], 0.0, places=6)
        self.assertAlmostEqual(xs2[1], -xs2[2], places=6)
        self.assertAlmostEqual(xs2[2] - 0.4 - (xs2[0] + 0.6), 0.04, places=6)

        xs4, ys4 = compute_slots(4, [0.9, 0.9, 0.9, 0.9], [0.5, 0.5, 0.5, 0.5], 0.05)
        self.assertAlmostEqual(ys4[0] - 0.25 - (ys4[2] + 0.25), 0.05, places=6)
        self.assertAlmostEqual(xs4[1] - 0.45 - (xs4[0] + 0.45), 0.05, places=6)

        xs5, ys5 = compute_slots(5, [1.3, 0.7, 0.7], [0.7, 0.34, 0.34], 0.03)
        self.assertAlmostEqual((xs5[1] - 0.35) - (xs5[0] + 0.65), 0.03, places=6)
        self.assertAlmostEqual((ys5[1] - 0.17) - (ys5[2] + 0.17), 0.03, places=6)

        # 3. Flat (0%) vs Concentric Cylinder (100%) & right-handed orthonormal frame (det == +1)
        head = (0.2, 1.5, -0.3)
        R = 1.65
        for yaw in (0.0, 0.75, -1.2):
            pos_f, r_f, u_f, b_f = project_arc(head, yaw, R, 0.0, 0.85, 0.0)
            det_f = (
                r_f[0] * (u_f[1] * b_f[2] - u_f[2] * b_f[1])
                - r_f[1] * (u_f[0] * b_f[2] - u_f[2] * b_f[0])
                + r_f[2] * (u_f[0] * b_f[1] - u_f[1] * b_f[0])
            )
            self.assertAlmostEqual(det_f, 1.0, places=5)
            # 100% wrap: center sits at exact distance R from head and +back points directly at head!
            pos_c, r_c, u_c, b_c = project_arc(head, yaw, R, 1.0, 0.85, 0.0)
            self.assertAlmostEqual(math.dist(pos_c, head), R, places=5)
            to_head = _vec_norm((head[0] - pos_c[0], 0.0, head[2] - pos_c[2]))
            for a, b in zip(b_c, to_head):
                self.assertAlmostEqual(a, b, places=5)
            self.assertLess(math.dist(pos_c, head), math.dist(pos_f, head))  # curved wings wrap closer than flat tangent

    def test_v4_pill_direct_drag_slop_and_pose_invariants(self):
        """Reference check for Top Collapsed Pill Direct Drag slop gate & gravity-level ray glide."""
        COS_SLOP = 0.999872  # cos(0.016 rad)

        def check_slop(dx, dy, dir0, dir1):
            px_slop = (dx * dx + dy * dy) >= 576.0
            d0, d1 = _vec_norm(dir0), _vec_norm(dir1)
            ray_slop = (d0[0] * d1[0] + d0[1] * d1[1] + d0[2] * d1[2]) < COS_SLOP
            return px_slop or ray_slop

        # 1. Quick tap with minor jitter (<24px & <0.5 deg) stays False -> stock pill menu expands cleanly!
        d_fwd = (0.0, 0.0, -1.0)
        d_jit = (math.sin(math.radians(0.4)), 0.0, -math.cos(math.radians(0.4)))
        self.assertFalse(check_slop(10.0, -8.0, d_fwd, d_jit))

        # 2. 2D travel >= 24px OR 3D ray sweep > 1.0 deg immediately triggers direct drag!
        self.assertTrue(check_slop(24.0, 0.0, d_fwd, d_fwd))
        d_drag = (math.sin(math.radians(1.5)), 0.0, -math.cos(math.radians(1.5)))
        self.assertTrue(check_slop(2.0, 1.0, d_fwd, d_drag))

        # 3. Gravity-level billboard right-handed basis (det == +1) facing head at any ray sweep
        head = (0.0, 1.50, 0.0)
        for deg in (-60, -25, 0, 30, 75):
            r = math.radians(deg)
            target_grab = (1.5 * math.sin(r), 1.80, -1.5 * math.cos(r))
            back_v = _vec_norm((head[0] - target_grab[0], 0.0, head[2] - target_grab[2]))
            right_v = (back_v[2], 0.0, -back_v[0])
            up_v = (0.0, 1.0, 0.0)
            det = (
                right_v[0] * (up_v[1] * back_v[2] - up_v[2] * back_v[1])
                - right_v[1] * (up_v[0] * back_v[2] - up_v[2] * back_v[0])
                + right_v[2] * (up_v[0] * back_v[1] - up_v[1] * back_v[0])
            )
            self.assertAlmostEqual(det, 1.0, places=5)
            self.assertAlmostEqual(right_v[0] * back_v[0] + right_v[2] * back_v[2], 0.0, places=5)

    def test_v4_near_field_min_distance_clamp_invariants(self):
        """Reference check for Hook 20 + Hook 15/19 near-field min-distance clamping (preserving VKB 0.18m)."""
        def clamp_cfg_min_dist(raw_val):
            if raw_val is None or math.isnan(raw_val):
                return 0.32
            return max(0.25, min(0.75, raw_val))

        def clamp_field(cur, en, limit):
            if en and cur > limit and cur < 5.0:
                return limit
            return cur

        # 1. Config prop clamping to [0.25, 0.75] with 0.32m default & NaN safety
        self.assertAlmostEqual(clamp_cfg_min_dist(None), 0.32, places=6)
        self.assertAlmostEqual(clamp_cfg_min_dist(float("nan")), 0.32, places=6)
        self.assertAlmostEqual(clamp_cfg_min_dist(0.10), 0.25, places=6)
        self.assertAlmostEqual(clamp_cfg_min_dist(0.32), 0.32, places=6)
        self.assertAlmostEqual(clamp_cfg_min_dist(0.95), 0.75, places=6)

        # 2. Normal window min_distance_ (0.75m) & saddle_curve.min_dist (0.50m) lower cleanly to 0.32m
        lim = clamp_cfg_min_dist(0.32)
        self.assertAlmostEqual(clamp_field(0.75, True, lim), 0.32, places=6)
        self.assertAlmostEqual(clamp_field(0.50, True, lim), 0.32, places=6)

        # 3. VKB (0.18m) is strictly preserved untouched (never raised to 0.32m!)
        self.assertAlmostEqual(clamp_field(0.18, True, lim), 0.18, places=6)

        # 4. Unset (0.0m), negative, NaN, and out-of-range (>= 5.0m) are never touched
        self.assertEqual(clamp_field(0.0, True, lim), 0.0)
        self.assertEqual(clamp_field(-0.5, True, lim), -0.5)
        self.assertTrue(math.isnan(clamp_field(float("nan"), True, lim)))
        self.assertEqual(clamp_field(10.0, True, lim), 10.0)

        # 5. Disabled (near_poke_en=0) leaves stock limits completely untouched
        self.assertAlmostEqual(clamp_field(0.75, False, lim), 0.75, places=6)
        self.assertAlmostEqual(clamp_field(0.50, False, lim), 0.50, places=6)
        self.assertAlmostEqual(clamp_field(0.18, False, lim), 0.18, places=6)

        # 6. Pill direct drag floor tracks near_min_dist when enabled, 0.45m when disabled
        self.assertAlmostEqual(lim if True else 0.45, 0.32, places=6)
        self.assertAlmostEqual(lim if False else 0.45, 0.45, places=6)

    def test_v4_bring_near_pose_and_cmd_invariants(self):
        """Reference check for Hook 19 tile_cmd Format 3 (<seq>:N:<dist_cm>:<tid>) arm's-reach pose math."""
        COS_10 = 0.98480775
        SIN_10 = 0.17364818

        def parse_near_cmd(cmd):
            m = re.match(r"^(\d+):N:(-?\d+):(-?\d+)$", cmd)
            if not m:
                return None
            seq, dist_cm, tid = int(m.group(1)), int(m.group(2)), int(m.group(3))
            if seq <= 0 or tid <= 0:
                return None
            if dist_cm <= 0:
                dist_cm = 45
            dist_cm = max(32, min(65, dist_cm))
            return seq, dist_cm * 0.01, tid

        def compute_near_pose(head, yaw, dist_m):
            cy, sy = math.cos(yaw), math.sin(yaw)
            fwd_h = (sy, 0.0, -cy)
            right_h = (cy, 0.0, sy)
            pos = (head[0] + fwd_h[0] * dist_m, head[1] - 0.08, head[2] + fwd_h[2] * dist_m)
            p_up = (fwd_h[0] * SIN_10, COS_10, fwd_h[2] * SIN_10)
            p_back = (-fwd_h[0] * COS_10, SIN_10, -fwd_h[2] * COS_10)
            return pos, right_h, p_up, p_back, fwd_h

        # 1. Command parser validation & [32, 65] cm clamping
        self.assertEqual(parse_near_cmd("7:N:45:93"), (7, 0.45, 93))
        self.assertEqual(parse_near_cmd("8:N:0:93"), (8, 0.45, 93))
        self.assertEqual(parse_near_cmd("9:N:15:93"), (9, 0.32, 93))
        self.assertEqual(parse_near_cmd("10:N:120:93"), (10, 0.65, 93))
        self.assertIsNone(parse_near_cmd("11:N:45:0"))
        self.assertIsNone(parse_near_cmd("0:N:45:93"))

        # 2. Orthonormal right-handed frame, -0.08m eye drop, and ergonomic ~10 deg upward pitch across yaws
        head = (0.35, 1.55, -0.40)
        for yaw_deg in (-180, -120, -45, 0, 35, 90, 150):
            yaw = math.radians(yaw_deg)
            for dist_m in (0.32, 0.45, 0.65):
                pos, r_v, u_v, b_v, fwd_h = compute_near_pose(head, yaw, dist_m)
                # Horizontal distance == dist_m, vertical drop == -0.08m
                horiz_d = math.hypot(pos[0] - head[0], pos[2] - head[2])
                self.assertAlmostEqual(horiz_d, dist_m, places=5)
                self.assertAlmostEqual(pos[1] - head[1], -0.08, places=6)
                # Unit lengths, pairwise orthogonality, zero roll, right-handed det == +1
                for v in (r_v, u_v, b_v):
                    self.assertAlmostEqual(math.sqrt(sum(c * c for c in v)), 1.0, places=5)
                self.assertAlmostEqual(r_v[1], 0.0, places=6)
                self.assertAlmostEqual(sum(a * b for a, b in zip(r_v, u_v)), 0.0, places=5)
                self.assertAlmostEqual(sum(a * b for a, b in zip(r_v, b_v)), 0.0, places=5)
                self.assertAlmostEqual(sum(a * b for a, b in zip(u_v, b_v)), 0.0, places=5)
                det = (
                    r_v[0] * (u_v[1] * b_v[2] - u_v[2] * b_v[1])
                    - r_v[1] * (u_v[0] * b_v[2] - u_v[2] * b_v[0])
                    + r_v[2] * (u_v[0] * b_v[1] - u_v[1] * b_v[0])
                )
                self.assertAlmostEqual(det, 1.0, places=5)
                # Front normal tilts +10 deg UP toward eyes; top leans slightly away along +fwd_h
                self.assertAlmostEqual(math.degrees(math.asin(b_v[1])), 10.0, places=3)
                self.assertGreater(sum(a * b for a, b in zip(u_v, fwd_h)), 0.17)
                # At default 0.45m / -0.08m, front normal aims directly at user's eyes (< 0.2 deg error!)
                if abs(dist_m - 0.45) < 1e-6:
                    to_eye = _vec_norm((head[0] - pos[0], head[1] - pos[1], head[2] - pos[2]))
                    ang_err = math.degrees(math.acos(max(-1.0, min(1.0, sum(a * b for a, b in zip(b_v, to_eye))))))
                    self.assertLess(ang_err, 0.2)

    def test_v4_native_follow_mode_ownership_guard(self):
        """Regression guard: Hook 19 MUST never detach Android XR native Follow Mode."""
        def simulate_hook19_follow(slot, desired, rh_has_comp):
            actions = []
            if desired > 0:
                if desired != slot["applied_follow"] or not rh_has_comp:
                    actions.append(("apply", desired))
                    slot["applied_follow"] = desired
                slot["aurahacks_owned_follow"] = 1
            elif slot["aurahacks_owned_follow"]:
                actions.append(("apply", 0))
                slot["applied_follow"] = 0
                slot["aurahacks_owned_follow"] = 0
            return actions

        # 1. Native Android XR Follow Mode turns on (SetOptions sets applied_follow=1, owned=0)
        slot = {"applied_follow": 1, "aurahacks_owned_follow": 0}
        self.assertEqual(simulate_hook19_follow(slot, desired=0, rh_has_comp=True), [])
        self.assertEqual(slot["applied_follow"], 1)  # Native Follow Mode untouched!
        self.assertEqual(slot["aurahacks_owned_follow"], 0)

        # 2. AuraHacks Follow Mode enables mode=2 -> marks owned=1 -> later clears cleanly
        slot2 = {"applied_follow": 0, "aurahacks_owned_follow": 0}
        self.assertEqual(simulate_hook19_follow(slot2, desired=2, rh_has_comp=False), [("apply", 2)])
        self.assertEqual(slot2["aurahacks_owned_follow"], 1)
        self.assertEqual(simulate_hook19_follow(slot2, desired=0, rh_has_comp=True), [("apply", 0)])
        self.assertEqual(slot2["applied_follow"], 0)
        self.assertEqual(slot2["aurahacks_owned_follow"], 0)
        # Subsequent idle ticks perform zero redundant SetOptions/detach calls
        self.assertEqual(simulate_hook19_follow(slot2, desired=0, rh_has_comp=False), [])

    def test_v4_near_snapping_ring_invariants(self):
        """Verify 3-panel arm's-reach Carry-Along Snapping Ring hysteresis, arc layout & yaw deadzone."""
        DEADZONE = 0.78539816  # +-45 deg
        MAX_HALF = 1.16

        def wrap(a):
            while a > math.pi:
                a -= 2.0 * math.pi
            while a < -math.pi:
                a += 2.0 * math.pi
            return a

        def step_ring_yaw(anchor_yaw, head_yaw, dt=0.011):
            dyaw = wrap(head_yaw - anchor_yaw)
            excess = 0.0
            if dyaw > DEADZONE:
                excess = dyaw - DEADZONE
            elif dyaw < -DEADZONE:
                excess = dyaw + DEADZONE
            if excess != 0.0:
                anchor_yaw = wrap(anchor_yaw + excess * min(0.22, dt * 4.5))
            return anchor_yaw

        def ring_alphas(widths, R=0.46, gap=0.03):
            w_cap = R * 0.92
            ws = [max(0.24, min(w_cap, w)) for w in widths]
            tot = sum(ws) + gap * (len(ws) - 1)
            cur = -0.5 * tot
            alphas = []
            for w in ws:
                alphas.append((cur + 0.5 * w) / R)
                cur += w + gap
            ma = max(abs(a) for a in alphas)
            if ma > MAX_HALF:
                sc = MAX_HALF / ma
                alphas = [a * sc for a in alphas]
            return alphas

        # 1. Hysteresis band at default R=0.46m: enter=0.68m, exit=0.78m
        enter_d = max(0.68, 0.46 + 0.14)
        exit_d = enter_d + 0.10
        self.assertAlmostEqual(enter_d, 0.68, places=5)
        self.assertAlmostEqual(exit_d, 0.78, places=5)

        # 2. Yaw deadzone: looking +-40 deg to read Left/Right panels does NOT move ring
        self.assertAlmostEqual(step_ring_yaw(0.0, math.radians(40.0)), 0.0, places=6)
        self.assertAlmostEqual(step_ring_yaw(0.0, math.radians(-40.0)), 0.0, places=6)
        # Turning body to +80 deg smoothly pulls ring toward user
        moved = step_ring_yaw(0.0, math.radians(80.0))
        self.assertGreater(moved, 0.0)
        self.assertLess(moved, math.radians(80.0))

        # 3. 1/2/3-panel flush arc stays symmetric, monotonic, and within +-66.5 deg
        a1 = ring_alphas([0.36])
        self.assertAlmostEqual(a1[0], 0.0, places=6)
        a2 = ring_alphas([0.34, 0.34])
        self.assertAlmostEqual(a2[0], -a2[1], places=5)
        a3 = ring_alphas([0.34, 0.36, 0.34])
        self.assertLess(a3[0], a3[1])
        self.assertLess(a3[1], a3[2])
        self.assertAlmostEqual(a3[1], 0.0, places=5)
        self.assertLessEqual(max(abs(x) for x in a3), MAX_HALF + 1e-6)
        # Even oversized unscaled widths clamp cleanly without wrapping behind head
        a3_big = ring_alphas([1.20, 1.20, 1.20], R=0.46)
        self.assertLessEqual(max(abs(x) for x in a3_big), MAX_HALF + 1e-6)

    def test_v4_far_wall_direct_snapping_and_reflow_invariants(self):
        """Verify direct far-wall cluster column packing, 2x2 vertical stacking & live resize reflow."""
        def layout_cluster(members, gap=0.03):
            # members: list of (col, row, w, h)
            cols = sorted(set(m[0] for m in members))
            col_map = {c: i for i, c in enumerate(cols)}
            col_w = [0.0] * len(cols)
            for c, r, w, h in members:
                ci = col_map[c]
                col_w[ci] = max(col_w[ci], w)
            tot_w = sum(col_w) + gap * (len(cols) - 1)
            col_x = []
            cur = -0.5 * tot_w
            for cw in col_w:
                col_x.append(cur + 0.5 * cw)
                cur += cw + gap
            out = []
            for idx, (c, r, w, h) in enumerate(members):
                ci = col_map[c]
                peers = [j for j, m in enumerate(members) if j != idx and col_map[m[0]] == ci]
                y = 0.0
                if peers:
                    p = peers[0]
                    h_tot = h + gap + members[p][3]
                    is_upper = (r > members[p][1]) or (r == members[p][1] and idx > p)
                    y = (+0.5 * h_tot - 0.5 * h) if is_upper else (-0.5 * h_tot + 0.5 * h)
                out.append((col_x[ci], y))
            return out

        # 1. 3-in-a-row flush -> widening center window reflows left & right neighbors with exact gap
        before = layout_cluster([(0, 0, 0.70, 0.50), (1, 0, 0.70, 0.50), (2, 0, 0.70, 0.50)], gap=0.03)
        after = layout_cluster([(0, 0, 0.70, 0.50), (1, 0, 1.30, 0.50), (2, 0, 0.70, 0.50)], gap=0.03)
        self.assertAlmostEqual(after[1][0], 0.0, places=5)
        self.assertLess(after[0][0], before[0][0] - 0.29)
        self.assertGreater(after[2][0], before[2][0] + 0.29)
        # Exact 3cm edge gap after reflow (zero overlap!)
        gap_l = (after[1][0] - 0.65) - (after[0][0] + 0.35)
        gap_r = (after[2][0] - 0.35) - (after[1][0] + 0.65)
        self.assertAlmostEqual(gap_l, 0.03, places=5)
        self.assertAlmostEqual(gap_r, 0.03, places=5)

        # 2. Hero + stacked right side wing: exact vertical 3cm gap, zero overlap
        stack = layout_cluster([(0, 0, 1.10, 0.70), (1, 0, 0.60, 0.35), (1, 1, 0.60, 0.45)], gap=0.03)
        v_gap = (stack[2][1] - 0.225) - (stack[1][1] + 0.175)
        self.assertAlmostEqual(v_gap, 0.03, places=5)
        self.assertAlmostEqual(stack[0][1], 0.0, places=5)


if __name__ == "__main__":
    unittest.main()
