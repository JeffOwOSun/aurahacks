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
    buf[mod.LT7911_LANE_PATCH_OFFSET : mod.LT7911_LANE_PATCH_OFFSET + 34] = mod.STOCK_LT7911_2LANE_SEQ

    edid = bytearray(256)
    edid[0:8] = b"\x00\xff\xff\xff\xff\xff\xff\x00"
    edid[18:21] = b"\x01\x03\x80"
    edid[38:54] = b"\x01" * 16
    edid[54:72] = mod.make_dtd(14850, 1920, 280, 88, 44, 1080, 45, 4, 5, 597, 336, flags=0x1E)
    edid[72:90] = mod.make_dtd(17820, 1920, 280, 88, 44, 1080, 45, 4, 5, 597, 336, flags=0x1E)
    edid[90:108] = mod.make_range_limits(55, 65, 50, 70, 340)
    edid[108:126] = mod.make_monitor_name("AXR Puck")
    edid[126] = 1
    edid[127] = (-sum(edid[:127])) & 0xFF
    # Stock CEA header + empty VDB (41 00) + Audio + Speaker + HDMI VSDB (20 bytes total -> dtd_start=20)
    cea_hdr = bytes.fromhex("020314f14100230904018301000065030c001000")
    edid[128 : 128 + len(cea_hdr)] = cea_hdr
    edid[255] = (-sum(edid[128:255])) & 0xFF
    buf[0x153E:0x163E] = edid
    return bytes(buf)


def make_synthetic_stock_sm():
    """Create a synthetic 7,773B CamX sensormodule matching QTI Parameter Parser V6.1.2 invariants."""
    sm = bytearray(7773)
    # Header directory matching stock lt7911 layout
    struct.pack_into("<I", sm, 0x1C, 0x1E55)
    struct.pack_into("<II", sm, 0xB8, 0x138, 0xDF8)  # Section 3: 298 entries x 12B
    struct.pack_into("<II", sm, 0xC4, 0xF30, 0x38)   # Section 2
    struct.pack_into("<II", sm, 0xD0, 0xF68, 0xEED)  # Section 1

    # Populate valid Section 3 entries (298 entries)
    for i in range(298):
        off, sz, ref = 0x02E0, 0, 0
        if i == 0x18:
            off, sz, ref = 0x0392, 348 * 3, 0x18
        elif i in (0x1B, 0x4B, 0x7B):
            sc_map = {0x1B: 0x07A6, 0x4B: 0x085E, 0x7B: 0x090E}
            off, sz, ref = sc_map[i], 132, i
        elif i in (0x33, 0x63, 0x93):
            reg_map = {0x33: 0x082E, 0x63: 0x08E2, 0x93: 0x0992}
            off, sz, ref = reg_map[i], 44, i
        elif i >= 0xA8:
            off, sz, ref = 0x09BE, 4, i
        struct.pack_into("<III", sm, 0x138 + i * 12, off, sz, ref)

    # Populate valid root IDs >= 0xA8 and tail subblock IDs >= 0xA8 in Section 1 (base 0xF68)
    s1 = 0xF68
    for idx, o in enumerate(mod.SM_ROOT_SHIFT_OFFS):
        struct.pack_into("<I", sm, s1 + o, 0xA8 + (idx % 120))
    for orig_s1_off, rel_offs in mod.SM_SUBBLOCK_SHIFT_OFFS.items():
        for idx, r in enumerate(rel_offs):
            struct.pack_into("<I", sm, s1 + orig_s1_off + r, 0xB4 + (idx % 80))

    # Populate mode IDs inside Mode 0/1/2 ResolutionData, StreamConfig & RegBlock
    for m_idx in range(3):
        res_base = s1 + 0x0392 + m_idx * 348
        for idx, o in enumerate(mod.SM_MODE_RES_ID_OFFS):
            struct.pack_into("<I", sm, res_base + o, 0x19 + (idx % 45) + m_idx * 48)
    for idx, o in enumerate(mod.SM_MODE_SC_ID_OFFS):
        struct.pack_into("<I", sm, s1 + 0x07A6 + o, 0x1C + idx)
    for idx, o in enumerate(mod.SM_MODE_REG_ID_OFFS):
        struct.pack_into("<I", sm, s1 + 0x082E + o, 0x34 + idx)

    # Mode count = 3 @ abs 0x12F2
    struct.pack_into("<I", sm, 0x12F2, 3)

    # Stock pixelArraySize & Mode 0/1/2 timings + RDI dimensions
    struct.pack_into("<II", sm, 0x11B4, 3840, 1080)
    struct.pack_into("<IIII", sm, 0x1326, 2200, 1125, 220, 45)
    struct.pack_into("<I", sm, 0x1336, 303600000)
    struct.pack_into("<d", sm, 0x1342, 30.0)
    struct.pack_into("<I", sm, 0x1366, 18)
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
    data_payload += struct.pack("<IIII", 0, 0, 5488, 4096)
    data_payload += struct.pack("<IIII", 0, 0, 5312, 3072)
    data_payload += struct.pack("<IIII", 16, 16, 5488, 4096)
    data_payload += struct.pack("<II", 0, 0)

    ehdr_size = 64
    shstr_off = ehdr_size
    data_off = shstr_off + ((len(shstrtab) + 7) & ~7)
    shoff = data_off + ((len(data_payload) + 7) & ~7)

    ehdr = bytearray(ehdr_size)
    ehdr[0:4] = b"\x7fELF"
    ehdr[4] = 2
    ehdr[5] = 1
    ehdr[6] = 1
    struct.pack_into("<Q", ehdr, 40, shoff)
    struct.pack_into("<HHH", ehdr, 58, 64, 3, 1)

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
            (31990, 3440, 160, 48, 32, 1440, 41, 3, 10, 60.0, 360.0, 110.0),
            (18127, 2560, 160, 48, 32, 1080, 31, 3, 10, 60.0, 360.0, 110.0),
            (26664, 3840, 160, 48, 32, 1080, 31, 3, 10, 60.0, 360.0, 110.0),
            (21060, 1920, 160, 48, 32, 1080, 45, 3, 5, 90.0, 360.0, 110.0),
            # Preset C 4-lane HBR2 modes (< 600 MHz single-port MIPI & < 720 MHz 4-lane DP):
            (53325, 3840, 160, 48, 32, 2160, 62, 3, 5, 60.0, 600.0, 145.0),
            (26863, 2560, 160, 48, 32, 1600, 46, 3, 6, 60.0, 600.0, 145.0),
            (23438, 1920, 160, 48, 32, 1200, 52, 3, 6, 90.0, 600.0, 145.0),
            (48700, 3440, 160, 48, 32, 1440, 63, 3, 10, 90.0, 600.0, 145.0),
        ]
        for pclk10, w, hb, hfp, hs, h, vb, vfp, vs, target_fps, max_pclk, max_hfreq in cases:
            dtd = mod.make_dtd(pclk10, w, hb, hfp, hs, h, vb, vfp, vs, 797, 334)
            dw, dh, fps, pclk_mhz, htot, vtot, hfreq = mod.decode_dtd(dtd)
            self.assertEqual((dw, dh), (w, h))
            self.assertEqual(dw % 2, 0)
            self.assertAlmostEqual(fps, target_fps, delta=0.05)
            self.assertLess(pclk_mhz, max_pclk)
            self.assertLess(hfreq, max_hfreq)
            # Single-port 4-lane MIPI D-PHY check (< 2500 Mbps/lane)
            self.assertLess(4.0 * pclk_mhz + 80.0, 2500.0)

    def test_crc8_and_crc64_determinism(self):
        self.assertEqual(mod.crc8_lt7911(b"\x00" * 100), mod.crc8_lt7911(b"\x00" * 100))
        sm = make_synthetic_stock_sm()
        stored = struct.unpack_from("<Q", sm, 0x1E55)[0]
        self.assertEqual(mod.parser_crc64(sm), stored)
        mutated = bytearray(sm)
        mutated[0x11B4] ^= 0x01
        self.assertNotEqual(mod.parser_crc64(bytes(mutated)), stored)

    def test_4lane_hbr2_patch_and_camx_overrides(self):
        fw = make_synthetic_stock_fw()
        fw4 = mod.patch_lt7911_4lane_hbr2(fw)
        self.assertEqual(len(fw4), len(fw))
        self.assertEqual(
            fw4[mod.LT7911_LANE_PATCH_OFFSET : mod.LT7911_LANE_PATCH_OFFSET + 34],
            mod.PATCH_LT7911_4LANE_SEQ,
        )
        # Ensure zero bytes outside 0x37F5..0x3816 were altered
        self.assertEqual(fw4[: mod.LT7911_LANE_PATCH_OFFSET], fw[: mod.LT7911_LANE_PATCH_OFFSET])
        self.assertEqual(fw4[mod.LT7911_LANE_PATCH_OFFSET + 34 :], fw[mod.LT7911_LANE_PATCH_OFFSET + 34 :])

        with tempfile.TemporaryDirectory() as td:
            src = os.path.join(td, "ovr.txt")
            dst = os.path.join(td, "ovr_out.txt")
            open(src, "w").write("bypassIPEICADependency=TRUE\nmaxRAWSizes=3\nmultiCameraEnable=TRUE\n")
            out = mod.patch_camx_overrides(src, dst, max_raw_sizes=8).decode("utf-8")
            self.assertIn("maxRAWSizes=8", out)
            self.assertNotIn("maxRAWSizes=3", out)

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

    def test_build_module_presets_a_and_b(self):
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
                # Presets A & B must keep 2-lane firmware code untouched
                self.assertEqual(
                    fw_patched[mod.LT7911_LANE_PATCH_OFFSET : mod.LT7911_LANE_PATCH_OFFSET + 34],
                    mod.STOCK_LT7911_2LANE_SEQ,
                )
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

    def test_build_module_preset_c_4k60_16x10_6mode(self):
        elf_bytes, _ = make_synthetic_chi_so()
        with tempfile.TemporaryDirectory() as td:
            fw_in = os.path.join(td, "stock_fw.bin")
            sm_in = os.path.join(td, "stock_sm.bin")
            chi_in = os.path.join(td, "stock_chi.so")
            ovr_in = os.path.join(td, "camxoverridesettings.txt")
            out_dir = os.path.join(td, "out")
            open(fw_in, "wb").write(make_synthetic_stock_fw())
            open(sm_in, "wb").write(make_synthetic_stock_sm())
            open(chi_in, "wb").write(elf_bytes)
            open(ovr_in, "w").write("maxRAWSizes=3\n")

            zip_path = mod.build_module(
                fw_in, sm_in, chi_in, out_dir, "C", verify_stock_crc=False, stock_ovr_path=ovr_in
            )
            self.assertTrue(os.path.exists(zip_path))

            with zipfile.ZipFile(zip_path, "r") as zf:
                self.assertIn("files/camxoverridesettings.txt", zf.namelist())
                self.assertIn("maxRAWSizes=8", zf.read("files/camxoverridesettings.txt").decode("utf-8"))
                fw_patched = zf.read("files/lt7911_fw.bin")
                sm_patched = zf.read("files/com.qti.sensormodule.longxunlt7911uxc.bin")

            # 4-lane HBR2 opcode sequence verified
            self.assertEqual(len(fw_patched), 34307)
            self.assertEqual(
                fw_patched[mod.LT7911_LANE_PATCH_OFFSET : mod.LT7911_LANE_PATCH_OFFSET + 34],
                mod.PATCH_LT7911_4LANE_SEQ,
            )

            # EDID verification: checksums, 30" 16:10 physical size, Standard Timings, CEA VICs & all 7 DTDs
            edid = fw_patched[0x153E:0x163E]
            self.assertEqual(sum(edid[:128]) % 256, 0)
            self.assertEqual(sum(edid[128:256]) % 256, 0)
            self.assertEqual((edid[21], edid[22]), (64, 40))
            self.assertEqual(edid[38:42], bytes([0xD1, 0x00, 0xD1, 0xC0]))
            self.assertEqual(edid[130], 21)
            self.assertEqual(edid[131], 0xF0)  # 0 native CEA DTDs (Base DTD#1 is sole native timing)
            self.assertEqual(edid[132:135], bytes([0x42, 0x10, 0x5F]))  # VIC 16 + VIC 95

            expected_dtds = [
                (54, 2560, 1600, 60.0),
                (72, 3440, 1440, 60.0),
                (149, 3840, 2160, 60.0),
                (167, 3840, 1080, 60.0),
                (185, 1920, 1200, 90.0),
                (203, 1920, 1080, 90.0),
                (221, 3440, 1440, 90.0),
            ]
            for off, ew, eh, efps in expected_dtds:
                dw, dh, fps, *_ = mod.decode_dtd(edid[off : off + 18])
                self.assertEqual((dw, dh), (ew, eh))
                self.assertAlmostEqual(fps, efps, delta=0.05)

            # Expanded 6-mode sensormodule verification: exact size 11,073B + CRC-64 + mode count
            self.assertEqual(len(sm_patched), 11073)
            self.assertEqual(
                mod.parser_crc64(sm_patched),
                struct.unpack_from("<Q", sm_patched, len(sm_patched) - 8)[0],
            )
            s3_off, s3_sz = struct.unpack_from("<II", sm_patched, 0xB8)
            s1_off, _ = struct.unpack_from("<II", sm_patched, 0xD0)
            self.assertEqual(s3_off, 0x138)
            self.assertEqual(s3_sz // 12, 298 + 3 * 48)
            self.assertEqual(struct.unpack_from("<II", sm_patched, s1_off + (0x11B4 - 0x0F68)), (7680, 2160))
            self.assertEqual(struct.unpack_from("<I", sm_patched, s1_off + (0x12F2 - 0x0F68)), (6,))


if __name__ == "__main__":
    unittest.main()
