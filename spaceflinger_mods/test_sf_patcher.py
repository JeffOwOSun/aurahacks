#!/usr/bin/env python3
"""
Synthetic unit tests for spaceflinger_mods/build_spaceflinger_mods.py.
Runs completely offline in CI without any proprietary vendor binaries.
"""

import os
import struct
import subprocess
import tempfile
import unittest
import zipfile

import build_spaceflinger_mods as mod


def make_synthetic_spaceflinger_so(path):
    """Create a sparse synthetic ELF64 file with matching RX PT_LOAD and hook instructions."""
    total_size = mod.RX_SEG_VADDR + mod.RX_SEG_NEW_SIZE + 0x100
    with open(path, "wb") as f:
        f.truncate(total_size)
        # Minimal ELF64 header with 3 program headers at offset 64
        ehdr = bytearray(64)
        ehdr[0:4] = b"\x7fELF"
        ehdr[4] = 2  # ELFCLASS64
        ehdr[5] = 1  # ELFDATA2LSB
        ehdr[6] = 1  # EV_CURRENT
        struct.pack_into("<Q", ehdr, 32, 64)       # e_phoff
        struct.pack_into("<HH", ehdr, 54, 56, 3)   # e_phentsize=56, e_phnum=3
        f.seek(0)
        f.write(ehdr)

        # PHDR[0]: PHDR, PHDR[1]: R LOAD, PHDR[2]: RX LOAD matching stock vaddr & size
        ph0 = struct.pack("<IIQQQQQQ", 6, 4, 64, 64, 64, 168, 168, 8)
        ph1 = struct.pack("<IIQQQQQQ", 1, 4, 0, 0, 0, 0x47AF578, 0x47AF578, 0x1000)
        ph2 = struct.pack(
            "<IIQQQQQQ",
            1,
            5,
            mod.RX_SEG_VADDR,
            mod.RX_SEG_VADDR,
            mod.RX_SEG_VADDR,
            mod.RX_SEG_ORIG_SIZE,
            mod.RX_SEG_ORIG_SIZE,
            0x1000,
        )
        f.seek(64)
        f.write(ph0 + ph1 + ph2)

        # Write exact expected stock instructions at the 3 hook sites
        for va, insn in (
            (mod.HOOK_PRECOMP_VA, mod.HOOK_PRECOMP_ORIG_INSN),
            (mod.HOOK_MESH_VA, mod.HOOK_MESH_ORIG_INSN),
            (mod.HOOK_COLLIDER_VA, mod.HOOK_COLLIDER_ORIG_INSN),
        ):
            f.seek(va)
            f.write(struct.pack("<I", insn))


class TestSpaceFlingerPatcher(unittest.TestCase):
    def test_encode_bl_roundtrip(self):
        insn = mod.encode_bl(mod.HOOK_MESH_VA, mod.ENTRY_MESH_VA)
        self.assertEqual(insn & 0xFC000000, 0x94000000)
        imm26 = insn & 0x03FFFFFF
        if imm26 & 0x02000000:
            imm26 -= 0x04000000
        self.assertEqual(mod.HOOK_MESH_VA + (imm26 << 2), mod.ENTRY_MESH_VA)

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

                patched = zf.read("files/libspaceflinger_jni_vulkan.so")

            # Verify RX PT_LOAD[2] extended cleanly
            p_filesz, p_memsz = struct.unpack_from("<QQ", patched, 64 + 2 * 56 + 32)
            self.assertEqual((p_filesz, p_memsz), (mod.RX_SEG_NEW_SIZE, mod.RX_SEG_NEW_SIZE))

            # Verify cave written verbatim
            self.assertEqual(
                patched[mod.CAVE_VA : mod.CAVE_VA + len(mod.SF_HOOKS_BLOB)],
                mod.SF_HOOKS_BLOB,
            )

            # Verify all 3 hook sites
            precomp_insns = struct.unpack_from("<6I", patched, mod.HOOK_PRECOMP_VA)
            self.assertEqual(precomp_insns[0], 0x2A1303E0)
            self.assertEqual(precomp_insns[2], mod.encode_bl(mod.HOOK_PRECOMP_VA + 8, mod.ENTRY_PRECOMP_VA))
            self.assertEqual(precomp_insns[4], 0xD360FC17)
            self.assertEqual(
                struct.unpack_from("<I", patched, mod.HOOK_MESH_VA)[0],
                mod.encode_bl(mod.HOOK_MESH_VA, mod.ENTRY_MESH_VA),
            )
            self.assertEqual(
                struct.unpack_from("<I", patched, mod.HOOK_COLLIDER_VA)[0],
                mod.encode_bl(mod.HOOK_COLLIDER_VA, mod.ENTRY_COLLIDER_VA),
            )

            # Refuse to double-patch an already-patched binary
            patched_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
            with self.assertRaises(AssertionError):
                mod.patch_spaceflinger_so(patched_path, os.path.join(td, "double.so"))


if __name__ == "__main__":
    unittest.main()
