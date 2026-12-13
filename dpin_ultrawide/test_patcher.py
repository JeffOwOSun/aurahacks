#!/usr/bin/env python3
"""
Synthetic unit tests for dpin_ultrawide/build_dpin_ultrawide.py.
Runs completely offline in CI without any proprietary vendor firmware blobs.
"""

import os
import struct
import tempfile
import unittest
import zipfile

import build_dpin_ultrawide as mod


def make_synthetic_stock_fw():
    """Create a synthetic 34,307B firmware fixture matching stock structural invariants."""
    buf = bytearray(b"\x00" * 34307)
    buf[0x1000:0x1004] = b"\x04\x02\x01\x00"
    edid = bytearray(256)
    edid[0:8] = b"\x00\xff\xff\xff\xff\xff\xff\x00"
    edid[18:21] = b"\x01\x03\x80"
    edid[54:72] = mod.make_dtd(14850, 1920, 280, 88, 44, 1080, 45, 4, 5, 597, 336, flags=0x1E)
    edid[72:90] = mod.make_dtd(17820, 1920, 280, 88, 44, 1080, 45, 4, 5, 597, 336, flags=0x1E)
    edid[90:108] = mod.make_range_limits(55, 65, 50, 70, 340)
    edid[108:126] = mod.make_monitor_name("AXR Puck")
    edid[126] = 1
    edid[127] = (-sum(edid[:127])) & 0xFF
    edid[128:132] = bytes([0x02, 0x03, 20, 0xF1])
    edid[255] = (-sum(edid[128:255])) & 0xFF
    buf[0x153E:0x163E] = edid
    return bytes(buf)


def make_synthetic_stock_sm():
    """Create a synthetic 7,773B CamX sensormodule matching stock offsets and CRC-64."""
    sm = bytearray(7773)
    struct.pack_into("<II", sm, 0x11B4, 3840, 1080)
    struct.pack_into("<I", sm, 0x1336, 303600000)
    struct.pack_into("<d", sm, 0x1342, 30.0)
    struct.pack_into("<II", sm, 0x173A, 3840, 1080)
    struct.pack_into("<IIII", sm, 0x1482, 1466, 750, 186, 30)
    struct.pack_into("<I", sm, 0x1492, 303600000)
    struct.pack_into("<d", sm, 0x149E, 30.0)
    struct.pack_into("<I", sm, 0x14C2, 25)
    struct.pack_into("<II", sm, 0x17F2, 2560, 720)
    struct.pack_into("<IIII", sm, 0x15DE, 858, 525, 138, 45)
    struct.pack_into("<I", sm, 0x15EE, 303600000)
    struct.pack_into("<d", sm, 0x15FA, 30.0)
    struct.pack_into("<I", sm, 0x161E, 25)
    struct.pack_into("<II", sm, 0x18A2, 1440, 480)
    crc = mod.parser_crc64(bytes(sm))
    struct.pack_into("<Q", sm, 0x1E55, crc)
    return bytes(sm)


def make_synthetic_chi_so():
    """Create a minimal valid 64-bit little-endian ELF containing a .data section with TargetRange structs."""
    shstrtab = b"\x00.shstrtab\x00.data\x00"
    data_payload = bytearray()
    # Two matching TargetRange entries (minw=0, minh=0, maxw in 4096..7999, maxh in 2160..6500)
    data_payload += struct.pack("<IIII", 0, 0, 5488, 4096)
    data_payload += struct.pack("<IIII", 0, 0, 5312, 3072)
    # One non-matching entry (should NOT be touched)
    data_payload += struct.pack("<IIII", 16, 16, 5488, 4096)
    # Trailing pad so loop bounds cover the last entry cleanly
    data_payload += struct.pack("<II", 0, 0)

    ehdr_size = 64
    shstr_off = ehdr_size
    data_off = shstr_off + ((len(shstrtab) + 7) & ~7)
    shoff = data_off + ((len(data_payload) + 7) & ~7)

    # ELF64 header
    ehdr = bytearray(ehdr_size)
    ehdr[0:4] = b"\x7fELF"
    ehdr[4] = 2  # ELFCLASS64
    ehdr[5] = 1  # ELFDATA2LSB
    ehdr[6] = 1  # EV_CURRENT
    struct.pack_into("<Q", ehdr, 40, shoff)
    struct.pack_into("<HHH", ehdr, 58, 64, 3, 1)  # shentsize=64, shnum=3, shstrndx=1

    # Section headers: 0=NULL, 1=.shstrtab, 2=.data
    sh0 = bytes(64)
    sh1 = struct.pack("<IIQQQQIIQQ", 1, 3, 0, 0, shstr_off, len(shstrtab), 0, 0, 1, 0)
    sh2 = struct.pack("<IIQQQQIIQQ", 11, 1, 3, 0, data_off, len(data_payload), 0, 0, 8, 0)

    buf = bytearray(ehdr)
    buf += shstrtab.ljust(data_off - shstr_off, b"\x00")
    buf += data_payload.ljust(shoff - data_off, b"\x00")
    buf += sh0 + sh1 + sh2
    return bytes(buf), data_off


class TestDpInPatcher(unittest.TestCase):
    def test_dtd_roundtrip_and_hbr2_limits(self):
        cases = [
            (31990, 3440, 160, 48, 32, 1440, 41, 3, 10, 60.0),
            (18127, 2560, 160, 48, 32, 1080, 31, 3, 10, 60.0),
            (26664, 3840, 160, 48, 32, 1080, 31, 3, 10, 60.0),
            (21060, 1920, 160, 48, 32, 1080, 45, 3, 5, 90.0),
        ]
        for pclk10, w, hb, hfp, hs, h, vb, vfp, vs, target_fps in cases:
            dtd = mod.make_dtd(pclk10, w, hb, hfp, hs, h, vb, vfp, vs, 797, 334)
            dw, dh, fps, pclk_mhz, htot, vtot, hfreq = mod.decode_dtd(dtd)
            self.assertEqual((dw, dh), (w, h))
            self.assertEqual(dw % 2, 0)
            self.assertAlmostEqual(fps, target_fps, delta=0.05)
            self.assertLess(pclk_mhz, 360.0, f"{w}x{h}@{target_fps} exceeds 2-lane HBR2 limit")
            self.assertLess(hfreq, 110.0, f"{w}x{h}@{target_fps} exceeds 0xFD Hmax")

    def test_crc8_and_crc64_determinism(self):
        self.assertEqual(mod.crc8_lt7911(b"\x00" * 100), mod.crc8_lt7911(b"\x00" * 100))
        sm = make_synthetic_stock_sm()
        stored = struct.unpack_from("<Q", sm, 0x1E55)[0]
        self.assertEqual(mod.parser_crc64(sm), stored)
        mutated = bytearray(sm)
        mutated[0x11B4] ^= 0x01
        self.assertNotEqual(mod.parser_crc64(bytes(mutated)), stored)

    def test_chi_usecase_selector_elf_patch(self):
        elf_bytes, data_off = make_synthetic_chi_so()
        with tempfile.TemporaryDirectory() as td:
            src = os.path.join(td, "stock_chi.so")
            dst = os.path.join(td, "patched_chi.so")
            open(src, "wb").write(elf_bytes)
            patched, count = mod.patch_chi_usecase_selector(src, dst, new_max_width=8192)
            self.assertEqual(count, 2)
            self.assertEqual(struct.unpack_from("<IIII", patched, data_off), (0, 0, 8192, 4096))
            self.assertEqual(struct.unpack_from("<IIII", patched, data_off + 16), (0, 0, 8192, 3072))
            self.assertEqual(struct.unpack_from("<IIII", patched, data_off + 32), (16, 16, 5488, 4096))

    def test_build_module_both_presets(self):
        elf_bytes, _ = make_synthetic_chi_so()
        for preset, exp_w1, exp_h1, exp_max_h in [("A", 5120, 1080, 1080), ("B", 6880, 1440, 1440)]:
            with tempfile.TemporaryDirectory() as td:
                fw_in = os.path.join(td, "stock_fw.bin")
                sm_in = os.path.join(td, "stock_sm.bin")
                chi_in = os.path.join(td, "stock_chi.so")
                out_dir = os.path.join(td, "out")
                open(fw_in, "wb").write(make_synthetic_stock_fw())
                open(sm_in, "wb").write(make_synthetic_stock_sm())
                open(chi_in, "wb").write(elf_bytes)

                zip_path = mod.build_module(fw_in, sm_in, chi_in, out_dir, preset, verify_stock_crc=False)
                self.assertTrue(os.path.exists(zip_path))

                with zipfile.ZipFile(zip_path, "r") as zf:
                    names = set(zf.namelist())
                    for req in [
                        "module.prop",
                        "customize.sh",
                        "post-fs-data.sh",
                        "uninstall.sh",
                        "system/bin/dpin-edid",
                        "files/lt7911_fw.bin",
                        "files/com.qti.sensormodule.longxunlt7911uxc.bin",
                        "files/com.qti.chiusecaseselector.so",
                    ]:
                        self.assertIn(req, names)

                    fw_patched = zf.read("files/lt7911_fw.bin")
                    sm_patched = zf.read("files/com.qti.sensormodule.longxunlt7911uxc.bin")

                self.assertEqual(len(fw_patched), 34307)
                edid = fw_patched[0x153E:0x163E]
                self.assertEqual(sum(edid[:128]) % 256, 0)
                self.assertEqual(sum(edid[128:256]) % 256, 0)
                w90, h90, fps90, *_ = mod.decode_dtd(edid[148:166])
                self.assertEqual((w90, h90), (1920, 1080))
                self.assertAlmostEqual(fps90, 90.0, delta=0.05)

                self.assertEqual(len(sm_patched), 7773)
                self.assertEqual(struct.unpack_from("<II", sm_patched, 0x11B4), (7680, exp_max_h))
                self.assertEqual(struct.unpack_from("<II", sm_patched, 0x173A), (3840, 1080))
                self.assertEqual(struct.unpack_from("<II", sm_patched, 0x17F2), (exp_w1, exp_h1))
                self.assertEqual(struct.unpack_from("<II", sm_patched, 0x18A2), (7680, 1080))
                for fps_off in (0x1342, 0x149E, 0x15FA):
                    self.assertEqual(struct.unpack_from("<d", sm_patched, fps_off)[0], 30.0)
                self.assertEqual(
                    mod.parser_crc64(sm_patched),
                    struct.unpack_from("<Q", sm_patched, 0x1E55)[0],
                )


if __name__ == "__main__":
    unittest.main()
