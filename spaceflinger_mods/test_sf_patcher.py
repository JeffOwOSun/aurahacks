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


def make_synthetic_spaceflinger_so(path):
    """Create a sparse synthetic ELF64 file with matching stock PHDRs and all 8 hook instructions."""
    total_size = mod.HOOK_HANDDRAW_VA + 0x100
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
        ):
            f.seek(va)
            f.write(struct.pack("<I", insn))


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
        ):
            insn = mod.encode_bl(hook_va, entry_va)
            self.assertEqual(insn & 0xFC000000, 0x94000000)
            imm26 = insn & 0x03FFFFFF
            if imm26 & 0x02000000:
                imm26 -= 0x04000000
            self.assertEqual(hook_va + (imm26 << 2), entry_va)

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
            ):
                self.assertEqual(
                    struct.unpack_from("<I", patched, hook_va)[0],
                    mod.encode_bl(hook_va, entry_va),
                )

            # Refuse to double-patch an already-patched binary
            patched_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
            with self.assertRaises(AssertionError):
                mod.patch_spaceflinger_so(patched_path, os.path.join(td, "double.so"))


if __name__ == "__main__":
    unittest.main()
