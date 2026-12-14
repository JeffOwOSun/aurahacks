#!/usr/bin/env python3
"""
Zero-brick XREAL Aura SpaceFlinger v2.0 KernelSU Module Builder:
  1. Adaptive Distance & Size Curvature Engine (Wrap Strength 0%..150%, R == D @ 100%,
     smoothstep width fade-in, 135 deg max wrap clamp, exact PanelRenderer <-> PanelCollider sync)
  2. Per-Window Independent Override (Auto / Force Flat / Custom Wrap %, keyed by TaskId & Package)
  3. Live Hot-Reload via PanelRenderer::Update hook (zero SystemUI restart or window resize needed)
  4. 2x-4K Precomposition Supersampling (1.0x..3.0x clamped 4096x4096)

No proprietary vendor binaries are stored in this repository. Run with `--pull`
to extract stock `/system_ext/lib64/libspaceflinger_jni_vulkan.so` directly from
your own rooted XREAL Aura Puck, patch it locally, and package `xreal_spaceflinger_mods.zip`.

Runtime controls via `xr-panel` CLI (SELinux-clean `debug.aurahacks.*` + persistent `/data/adb/aurahacks/panel.conf`):
  xr-panel status
  xr-panel strength 100         # 100% eye-centered equidistant wrap (R == D)
  xr-panel strength 135         # Strong immersive wrap (0 = flat, max 150)
  xr-panel aspect 16:10         # uw (1.85) | 16:10 (1.50) | all (0)
  xr-panel supersample 2.0      # 1.0..3.0x (clamped 4096x4096)
  xr-panel override <pkg|tid> <auto|flat|0..150>
  xr-panel tasks                # List live Home Space windows & active overrides
  xr-panel sync-tasks           # Sync saved package overrides to live TaskIds
"""

import argparse
import hashlib
import os
import struct
import subprocess
import tempfile
import zipfile

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(SCRIPT_DIR)

# Target binary constants verified on axrpuck Android XR 14 (UXP4.261012.001.O5)
RW_DATA_VADDR = 0x4D37330
RW_DATA_ORIG_FILESZ = 0xC108
RW_DATA_ORIG_MEMSZ = 0x11818
RW_DATA_NEW_MEMSZ = 0x12CD0  # Ends cleanly at 0x4D4A000 (5 KB zero-init .bss @ 0x4D48C00..0x4D4A000)

BSS_VA = 0x4D48C00
CAVE_VA = 0x4D4A000
CAVE_SEG_SIZE = 0x4000       # 16 KB appended RX PT_LOAD segment

ENTRY_PRECOMP_VA = 0x4D4A000
ENTRY_MESH_VA = 0x4D4A0A8
ENTRY_COLLIDER_VA = 0x4D4A0C0
ENTRY_UPDATE_VA = 0x4D4A100

HOOK_PRECOMP_VA = 0x486DD10
HOOK_PRECOMP_ORIG_INSN = 0x7140067F   # cmp w19, #0x1000
HOOK_MESH_VA = 0x495CC20
HOOK_MESH_ORIG_INSN = 0x940D8680      # bl CreateSplitPanelMesh@plt
HOOK_COLLIDER_VA = 0x48EEFE8
HOOK_COLLIDER_ORIG_INSN = 0x940F4B8C  # bl hasRayInputIntersection@plt
HOOK_UPDATE_VA = 0x495B6D4
HOOK_UPDATE_ORIG_INSN = 0x940D8B13    # bl MeshRenderer::GetPrimitiveCount@plt

# Duplicate PT_NOTE at PHDR[11] mirrors PHDR[9] GNU_PROPERTY (vaddr=0x318, filesz=0x20)
DUP_NOTE_VADDR = 0x318
DUP_NOTE_SIZE = 0x20

# Precompiled freestanding ARM64 code blob from sf_hooks.c (5279 bytes, zero .data/GOT relocs, BTI-clean).
# Verified SHA-256: 1db16f04100967a0896386ccd0563cb4da56e44ecfeb539259166e5ba4ee097e
SF_HOOKS_HEX = (
    "5f2403d5fe0f1ef8f44f01a9f403002a1f040071e0031faa2b040054f303012a"
    "3f040071cb0300545400009439000094e8ffffd000102e1e6202221e01014cbd"
    "08b0a8522020201e004c211e0110211e0020211e21cc201e8002221e2008201e"
    "2108221e0201271e0020221e20d4221e0d0100540201271e4318201e4218211e"
    "6020221e624c221e0008221e2108221e0800381e2900381e008109aaf44f41a9"
    "fe0742f8c0035fd65f2403d55f2403d5e20308aae30314aae403132a47000014"
    "5f2403d55f2403d5fd7bbba9e00701a9e20f02a9e41703a9e61f04a9e00317aa"
    "e10302aa2b010094e61f44a9e41743a9e20f42a9e00741a9fd7bc5a847dffd17"
    "5f2403d55f2403d5e10313aad20200145f2403d5fe4fbfa9e8fffff0f30300aa"
    "0821443908020036d30000b4e8fffff0088940f9680208cb1fc900f103010054"
    "e8fffff0138900f946030094e8ffffd008054cb91f00086bc1000054fe4fc1a8"
    "c0035fd63f030094e8fffff0138900f9fe4fc1a85d0300145f2403d5ff8300d1"
    "e103009120008052fffb00a9ff0300f9302efe97e803002ae0031faa88010035"
    "699b86d2e80740f90b7d8052c9f6baf249d0dbf26963e8f2087d499be90340f9"
    "0afd529348fd488b20210b9bfe0b40f9ff830091c0035fd65f2403d5ff4303d1"
    "e84b00fdfe4f00f9f85f0aa9f803042af70303aaf6570ba9f50301aaf44f0ca9"
    "f30302aaf40300aadcffff97f60300aac0ffff97a006402d08008012ff231129"
    "08f8a75209f0a752e1330291e2230291e3130291e4030291e5f30191e6e30191"
    "e00317aae87f1029ff270f296a0000940840201ed70500b4b8050035e00240b9"
    "a80000940870403968000034000c40bd0200001400103e1ee47b40bd080000b0"
    "e38f40b9033143bde8ffffd0161000f90038241e08054cb9030400b90810012d"
    "081800b928008052087000390140211e0820201e224c201ee183502d0004022d"
    "4020231e4d020054080000b0023943bd0020221ecb010054e38b4f2d00c0221e"
    "21c0221e84c0221e05c1221e1f2003d5018d0070020000b042c80d9142c0221e"
    "63c0221e80008052e0adfd970821201ec902005400e4006fe8031faae9230091"
    "2069a83c084100911fc101f1a1ffff54a01e40bda86640390820201e0d020054"
    "0802003428008052a00240fd890c8052e8730039e823009108710091e00700fd"
    "e82300bd11000014e80313aae00314aae10315aaabd0fd971800001448feff34"
    "e8e29652e9230091281aa772000d040ee84d82526850b772e81b00b928510091"
    "49008052e00700fd2a008052e93b00b9f52300910a010039e80313aae00314aa"
    "e10315aa00102e1e01102e1e02102e1e2200805299d0fd97f44f4ca9fe4f40f9"
    "f6574ba9e84b40fdf85f4aa9ff430391c0035fd65f2403d5ffc301d1e923026d"
    "0940201e0000c03de0030091eb2b016d2840201efe6703a9f85f04a9f70302aa"
    "f80301aaf65705a9f50304aaf60303aaf44f06a9f30306aaf40305aae003803d"
    "ac000094f903002ae0030091a1adfd970140211e0820201e080000b0e0030091"
    "204c201e0190261e0020211e011d43bd08d4211e01102e1e2b4c201e6a09291e"
    "6909281e4f0100940840201e4041201ee003192a2141201e0241201e84010094"
    "580000b4190300b9570000b4ea0200bd560000b4c90200bd550000b4a80200bd"
    "540000b48b0200bd530000b4600200bd01182b1e02e4002f0820201ef44f46a9"
    "f65745a9f85f44a9fe6743a9e923426deb2b416d20cc221effc30191c0035fd6"
    "5f2403d5e9031faae8ffffd0082130910a01098b4a7140398a0000340a6969b8"
    "5f01006b0003005429a100913f0114f101ffff54e9031faaeaffffd04a913091"
    "4b8542388b010034290500913f8100f181ffff54eafffff00c0580524b2542b9"
    "691140926b0500112c21ac9b4b2502b99f7100390a05805228210a9b000100b9"
    "020000140801098be00308aac0035fd65f2403d5c00900b4a10900b40820201e"
    "61090054200040fd080000b001e8a00e02f8a02e401ca12e02d4200e00a541fd"
    "01e4a22e00e4002f283c0c0e2900261e2801082ac8070037ffc300d1fe4f02a9"
    "f30300aae203803de4feff97c9feff976002c03de0430091e007803d3d000094"
    "00e4002f1f080031e0050054e503c03df303002a1f040071cb030054090000b0"
    "0a0000b0e8031faa202143bd413d43bde9ffffd0292130912a01088b4b714039"
    "2b0200344a0540b95f01136bc10100542a01088b431140bd6020251e62cc251e"
    "4020201e0d0100546338251e4208211e6440211e6820201e834c231e6020221e"
    "8902005408a100911f0114f161fdff54e0430091cb000094e303c03d0240201e"
    "e003132a61040c5e6040201e0001009401102e1e02e4002f0820201e2118201e"
    "20cc221efe4f42a9ffc30091c0035fd62801088b00102e1e02e4002f010d40bd"
    "0018211e2820201e00cc221ef6ffff175f2403d5201600b4080440f9e81500b4"
    "ff8301d10000c03df85f03a957018052f65704a9150000b0b5f20f91f44f05a9"
    "f3031f2a140000b094420d91160000b0d60a1291180000b018370f91fe1300f9"
    "e007803de90f40f9291100b4284141398800003708fd41d32945019102000014"
    "28a545a91f1d00f123100054091000b42a0140395f0d0171e10100542b008052"
    "7f1d00f1200100542c696b388d6a6b386b0500919f010d6b40ffff546b0900d1"
    "7f1500f18900005420008012930d00346d0000141f3100f1a30d00545fdd0171"
    "c10300542b0080527f3100f1200100542c696b38ad6a6b386b0500919f010d6b"
    "40ffff546b0900d17f2d00f1630200541f3100f1c00b00542c3140398ac10051"
    "5f250071280a0054eb031f2a29350091083500d16b31171b6bc10051880900b4"
    "2c154038080500d18dc10051bf25007129ffff54460000141f5500f182040054"
    "1f4100f1430900545fcd017101090054ec031faa2a050091eb030caa9f3d00f1"
    "e0000054cc020b8b4d696b388c054039bf010c6b6c05009100ffff541f4100f1"
    "600700547f3d00f1230700542c4140398ac100515f25007188050054eb031f2a"
    "29450091084500d16b31171b6bc10051e80400b42c154038080500d18dc10051"
    "bf25007129ffff54210000145fcd0171e10400542b0080527f5500f120010054"
    "2c696b380d6b6b386b0500919f010d6b40ffff546b0900d17f5100f123faff54"
    "1f5500f1400300542c5540398ac100515f250071a8010054eb031f2a29590091"
    "085900d16b31171b6bc10051080100b42c154038080500d18dc10051bf250071"
    "29ffff5402000014eb031f2a7f01007142c94a7a60319f5a730000351f080031"
    "000200541f000071cc010054e0430091ae9bfd97e00700a9210100b4e0030091"
    "b09bfd97c0000034e003c03d730600117f1a0071e007803d61edff5400008012"
    "f44f45a9fe1340f9f65744a9f85f43a9ff830191c0035fd600008012c0035fd6"
    "5f2403d5ff8301d1e923046d08102f1eeb2b036dfe4f05a9e00500b4080440f9"
    "f30300aa880500b4e00313aac9a0fd97680640f9080500b4000140f9c00400b4"
    "080040f9880400b4083940f9480400b40940201e2b40201e4a40201e00013fd6"
    "a00300b4e84300911e9dfd97e81340f9280300b40001c03de003803de80740f9"
    "a80200b4e0030091b2a0fd976139211e2039201e080000b04239221e2108211e"
    "0004001f012143bd4000021f0020211e24010054080000b000c0211e013543bd"
    "0020211e204c201e0110231e0020211e28cc201e0041201efe4f45a9e923446d"
    "eb2b436dff830191c0035fd65f2403d503e4002f1f080031610000546040201e"
    "c0035fd6080000b0043943bd0020241e64ffff54080000b0041143bd2020241e"
    "e4feff54e8fffff01f040071041941bdab030054e8fffff0082141b91f050071"
    "2b030054e9fffff0292541b93f01006b01010054e8fffff0042941bd01102c1e"
    "8020211ec9fcff54e8031f2a19000014e9031faa0a0500d1ebfffff06bb10491"
    "5f0109eb000100546c8540b8290500919f01006b61ffff5464c15fbc3f0108eb"
    "e3fdff5405102c1e8020251e89faff54e8fffff0051d41bd28008052a820201e"
    "8d0000540118211e2020251e84f9ff54090000b003e4002f06102e1e210943bd"
    "090000b00710301e252543bd090000b00128211e2118251e2820201e614c211e"
    "2020261ec1cc211e0610211e1f0100713008211e2118071f060a211e212943bd"
    "090000b0272143bd8408271ec504051fc51c251ea408241e8020271e04f6ff54"
    "080000b0033543bd080000b0051543bd8841a8524020231e0018251e624c221e"
    "0310231e4020231e62cc221e4218241e0020211e204c201e0101271e4020201e"
    "004c221e02e4002f0020211e43cc201e9bffff175f2403d5ff8301d1e923016d"
    "fe1300f9f85f03a9f65704a9f44f05a9e00300b4f40301aaaacdfd97f30300aa"
    "940300b4730300b43cfdff97f50300aa20fdff97080000b088b641bd001943bd"
    "0021201e64020054080000b089ba41bd002d43bd2021201ec4010054800240b9"
    "10feff9708704039f60300aaf7ffffd008020034c81a40b9e9064cb91f01096b"
    "f8079f1ab50100b512000014f3031faae00313aaf44f45a9f65744a9fe1340f9"
    "f85f43a9e923416dff830191c0035fd638008052f50000b4c81240f9a80208cb"
    "1fdd01f108979f1a1f05007121feff540041201e2141201e08008012ff230529"
    "08f8a752e1b30091e87f012908f0a752e2a30091e3330091e4230091e5130091"
    "e6030091e00314aaff230029a2fdff97c872403948050034c10a40bd2820201e"
    "e8d79f1a0820201ee9d79f1a2801084a080100524d0200542820201e0d020054"
    "0238211e0020211e080000b0090000b000cc211e4340211e4820201e624c221e"
    "234143bd1f0300714018201e020d43bd621c221e0020221ee8c79f1ae9064cb9"
    "ea2f40b9e02b40bde20f40bdd51200f9c91a00b9ca0600b9c00a022d48010034"
    "e00740bd02e4002f2820201e2008201e00cc221ec00e00bdb6ffff170820201e"
    "8d000054e00314aa7c46f097b1ffff17e82f40b9e02b40bde10f40bddf0600f9"
    "c80600b9e8064cb9c006022dc81a00b928008052d51200f9c8720039a5ffff17"
    "5f2403d5ffc301d1000000b000cc0e91e1030091fe3300f9eaa3fd97e803002a"
    "1f04007120008052ab020054e903403969020034e90340392ac100515f250071"
    "e8010054ea03082ae8030091e0031f2a080140b24a0500d14b01805209240b1b"
    "20c10051ca0000b4091540384a0500d12cc100519f25007129ffff54fe3340f9"
    "ffc30191c0035fd65f2403d5ffc303d10010201ef44f0ea9f303002a000000b0"
    "00241091ea6300fde9a30c6dfe6f00f94a00009401102e1e4855a852000000b0"
    "00600d910020211e204c201e0110211e0020211e28cc201e0001271e3f000094"
    "0ae4002f0820201ec862a8520101271e000000b000a01191404d201e0020211e"
    "29cc201e00102f1e340000940820201e0190221ee8ffffd0e9fffff008010cbd"
    "e8fffff0f4fffff0000000b0008c0f91404d201ee1830191291901bd9f2201b9"
    "0020211e2acc201e0a1d01bd9da3fd971f0400716b000054e083019132000094"
    "000000b000881091e103009195a3fd971f0400716b000054e00300912a000094"
    "20c1221e41c1221ee8ffffd002c1221e842241b913050cb9e8fffff029008052"
    "1f2003d5612400700200009042f0109180008052e303132a092104399baafd97"
    "f44f4ea9fe6f40f9e9a34c6dea6340fdffc30391c0035fd65f2403d5ffc301d1"
    "e1030091e83300fd0840201efe3700f974a3fd971f040071cb000054e8034039"
    "88000034e0030091d6fefd970840621e0041201efe3740f9e83340fdffc30191"
    "c0035fd65f2403d5e01300b408004039a8130034e8ffffd0092141b93f7d0071"
    "2c130054f44fbfa900e4002f2d0080d20190241e0f0000900d00c2f2e1031faa"
    "e22d43bd0a0400912b00c0d22c0080520d00e1f24e018052efffffd0efa10491"
    "d062a852f1ffffd031920491227c4093217c60d34404001145080011e30302aa"
    "06686338dfac0071cd000054dfb00071c0000054dfec0071800000540a000014"
    "df800071e10000546304009121000b8b4204001184040011a5040011f1ffff17"
    "060e003421fc609307686138f3e800517f2a0031e3040054e1031f2a211c0e1b"
    "47696338e603042af403052a6304009142040011e4c00051a504001121c00051"
    "9f280071c4040011a3feff547f2a003103030054ffe8007160000054fff40071"
    "810200544304001103e4002f04c8633885c00051bf240071e802005442c1348b"
    "83c00051441440386400221ec604001183c000517f2800716310011f23ffff54"
    "c304001125008052e203062a0b000014617c4093026861388321c29a5fec0071"
    "62000d8a449840fa4107005421040091f9ffff17e5031f2a9fb8007161020054"
    "427c4093430800910268633844c000519f240071a80100544440201e4401038b"
    "42c00051630400114500221e8214403845c00051bf280071a30c041f8408221e"
    "03ffff5425008052250300343f040071eb0200546820201e0402271e034c231e"
    "6020241e83cc231e3f0500712b010054e203092ae4030faa85c05fb8bf00016b"
    "40010054420400f18420009161ffff5422ce298b29050011092101b9410000b9"
    "430400bd02000014830000bd617c4093026861388321c29a5fec007162000d8a"
    "449840fa6100005421040091f9ffff1702c86138620000343f8100718befff54"
    "f44fc1a8c0035fd6cdccccbecdcccc3c295c0f3ee4cb1640cdcc4c3ecdcc4c3d"
    "0ad7233c6666263f3333b33ecdcccc3d8fc2f53c6666e63ecdcccc3eae47613e"
    "0ad7a33b00000000cdcccc3e295c0f3e43617074696f6e0064656275672e6175"
    "72616861636b732e63757276655f737472006d657368207461736b3d25642057"
    "3d252e32666d20483d252e32666d20443d252e32666d20533d252e3266202d3e"
    "2052773d252e32666d20526c3d252e32666d0064656275672e61757261686163"
    "6b732e70616e656c5f7665720073706163652d7472616e73666f726d2d746173"
    "6b2d0064656275672e617572616861636b732e63757276655f6f760077696e64"
    "6f772d7461736b2d0064656275672e617572616861636b732e70616e656c5f73"
    "730064656275672e617572616861636b732e63757276655f6f76320063666720"
    "7625753a207374723d252e30662525206173703d252e32662073733d252e3266"
    "78206f763d25640064656275672e617572616861636b732e63757276655f6173"
    "700073706163652d726f6f742d7461736b2d00417572614861636b73534600"
)
SF_HOOKS_BLOB = bytes.fromhex(SF_HOOKS_HEX)
assert len(SF_HOOKS_BLOB) == 5279


def align_up(val, align):
    return (val + align - 1) & ~(align - 1)


def encode_bl(pc, dst):
    diff = dst - pc
    assert diff % 4 == 0, "BL target must be 4-byte aligned"
    assert -(1 << 27) <= diff < (1 << 27), f"BL offset out of +/-128MB range: {diff:#x}"
    return 0x94000000 | ((diff >> 2) & 0x03FFFFFF)


def compile_sf_hooks_from_source(ndk_bin):
    """Recompile sf_hooks.c directly via Android NDK clang + lld."""
    src_c = os.path.join(SCRIPT_DIR, "sf_hooks.c")
    with tempfile.TemporaryDirectory() as td:
        obj = os.path.join(td, "sf_hooks.o")
        elf = os.path.join(td, "sf_hooks.elf")
        out_bin = os.path.join(td, "sf_hooks.bin")
        ld_file = os.path.join(td, "sf_hooks.ld")
        with open(ld_file, "w", encoding="utf-8") as f:
            f.write(
                f"SECTIONS {{\n"
                f"  . = {CAVE_VA:#x};\n"
                f"  .blob : {{\n"
                f"    *(.text.entry_precomp)\n"
                f"    *(.text.entry_mesh)\n"
                f"    *(.text.entry_collider)\n"
                f"    *(.text.entry_update)\n"
                f"    *(.text .text.*)\n"
                f"    *(.rodata .rodata.*)\n"
                f"  }}\n"
                f"  . = {BSS_VA:#x};\n"
                f"  .bss (NOLOAD) : {{\n"
                f"    *(.bss .bss.* COMMON)\n"
                f"  }}\n"
                f"  /DISCARD/ : {{ *(.comment) *(.note.*) *(.eh_frame*) *(.ARM.*) }}\n"
                f"}}\n"
            )
        subprocess.check_call(
            [
                os.path.join(ndk_bin, "aarch64-linux-android34-clang"),
                "-Os", "-Wall", "-Wextra", "-Werror",
                "-ffreestanding", "-fno-builtin", "-fno-stack-protector",
                "-fno-asynchronous-unwind-tables", "-fno-unwind-tables",
                "-fomit-frame-pointer", "-mbranch-protection=bti",
                "-c", src_c, "-o", obj,
            ]
        )
        subprocess.check_call(
            [
                os.path.join(ndk_bin, "ld.lld"),
                "-T", ld_file, "--nostdlib",
                "--defsym=plt_property_get=0x4cb3e20",
                "--defsym=plt_atof=0x4ccabc0",
                "--defsym=plt_create_split_panel_mesh=0x4cbe620",
                "--defsym=plt_create_panel=0x4cbe638",
                "--defsym=plt_has_ray_input_intersection=0x4cc1e18",
                "--defsym=plt_node_get_parent=0x4cb1828",
                "--defsym=plt_node_is_valid=0x4cb1840",
                "--defsym=plt_node_get_world_pos=0x4cb2d10",
                "--defsym=plt_node_get_world_scale=0x4cb5ad0",
                "--defsym=plt_camera_mgr_get_camera=0x4cb1ea0",
                "--defsym=plt_mesh_get_prim_count=0x4cbe320",
                "--defsym=plt_clock_gettime=0x4cd5a50",
                "--defsym=plt_log_print=0x4cb5a88",
                "--defsym=fn_panel_update_mesh_all=0x495c818",
                obj, "-o", elf,
            ]
        )
        sh_out = subprocess.check_output([os.path.join(ndk_bin, "llvm-readelf"), "-S", elf], text=True)
        assert " .data " not in sh_out, "sf_hooks.c must have zero initialized .data (use zero-init .bss)"
        subprocess.check_call(
            [os.path.join(ndk_bin, "llvm-objcopy"), "-O", "binary", "--only-section=.blob", elf, out_bin]
        )
        nm_out = subprocess.check_output([os.path.join(ndk_bin, "llvm-nm"), elf], text=True)
        syms = {}
        for line in nm_out.splitlines():
            parts = line.split()
            if len(parts) >= 3:
                syms[parts[2]] = int(parts[0], 16)
        with open(out_bin, "rb") as f:
            blob = f.read()
        return (
            blob,
            syms["aurahacks_calc_precomp_size"],
            syms["aurahacks_panel_update_mesh"],
            syms["aurahacks_ray_intersect"],
            syms["aurahacks_panel_update_hook"],
        )


def patch_spaceflinger_so(
    stock_so_path,
    out_so_path,
    cave_blob=SF_HOOKS_BLOB,
    precomp_va=ENTRY_PRECOMP_VA,
    mesh_va=ENTRY_MESH_VA,
    collider_va=ENTRY_COLLIDER_VA,
    update_va=ENTRY_UPDATE_VA,
):
    """Patch stock libspaceflinger_jni_vulkan.so cleanly with appended 16KB RX PT_LOAD & 5KB .bss."""
    with open(stock_so_path, "rb") as f:
        raw = f.read()

    assert raw[:4] == b"\x7fELF" and raw[4] == 2 and raw[5] == 1, "Expected 64-bit little-endian ELF"
    assert len(cave_blob) <= CAVE_SEG_SIZE, f"Code blob overflow: {len(cave_blob)} > {CAVE_SEG_SIZE}"

    buf = bytearray(raw)

    # 1. Verify all 4 untouched stock instructions before patching (refuses double-patch!)
    assert struct.unpack_from("<I", buf, HOOK_PRECOMP_VA)[0] == HOOK_PRECOMP_ORIG_INSN, (
        f"Unexpected instruction at PrecompositedPanelController::Update ({HOOK_PRECOMP_VA:#x})"
    )
    assert struct.unpack_from("<I", buf, HOOK_MESH_VA)[0] == HOOK_MESH_ORIG_INSN, (
        f"Unexpected instruction at PanelRenderer::UpdateMesh ({HOOK_MESH_VA:#x})"
    )
    assert struct.unpack_from("<I", buf, HOOK_COLLIDER_VA)[0] == HOOK_COLLIDER_ORIG_INSN, (
        f"Unexpected instruction at PanelCollider::HasIntersection ({HOOK_COLLIDER_VA:#x})"
    )
    assert struct.unpack_from("<I", buf, HOOK_UPDATE_VA)[0] == HOOK_UPDATE_ORIG_INSN, (
        f"Unexpected instruction at PanelRenderer::Update ({HOOK_UPDATE_VA:#x})"
    )

    # 2. Parse ELF64 program headers
    e_phoff = struct.unpack_from("<Q", buf, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", buf, 54)
    assert e_phentsize == 56, f"Unexpected e_phentsize={e_phentsize}"

    phdrs = []
    for i in range(e_phnum):
        po = e_phoff + i * e_phentsize
        phdrs.append(list(struct.unpack_from("<IIQQQQQQ", buf, po)))

    # 3. Extend stock RW PT_LOAD[4] p_memsz to provide 5KB zero-initialized .bss @ 0x4D48C00..0x4D4A000
    found_rw = False
    dup_note_idx = -1
    for i, ph in enumerate(phdrs):
        p_type, p_flags, p_off, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = ph
        if p_type == 1 and p_vaddr == CAVE_VA:
            raise AssertionError("Input ELF already contains AuraHacks RX PT_LOAD @ 0x4d4a000")
        if p_type == 1 and p_vaddr == RW_DATA_VADDR and p_filesz == RW_DATA_ORIG_FILESZ and p_memsz == RW_DATA_ORIG_MEMSZ:
            ph[6] = RW_DATA_NEW_MEMSZ
            found_rw = True
        if p_type == 4 and p_vaddr == DUP_NOTE_VADDR and p_filesz == DUP_NOTE_SIZE:
            dup_note_idx = i

    assert found_rw, "Could not locate stock RW PT_LOAD segment (vaddr=0x4d37330, memsz=0x11818)"
    assert dup_note_idx >= 0, "Could not locate duplicate PT_NOTE (0x318) slot to repurpose for RX PT_LOAD"

    # 4. Append page-aligned 16KB RX PT_LOAD segment at EOF (zero-padded to 0x1000)
    cave_file_off = align_up(len(buf), 0x1000)
    buf.extend(b"\x00" * (cave_file_off - len(buf)))
    buf.extend(cave_blob)
    buf.extend(b"\x00" * (CAVE_SEG_SIZE - len(cave_blob)))

    new_rx_phdr = [
        1,              # PT_LOAD
        5,              # PF_R | PF_X
        cave_file_off,  # p_offset (4KB aligned)
        CAVE_VA,        # p_vaddr  (4KB aligned, > all existing PT_LOADs)
        CAVE_VA,        # p_paddr
        CAVE_SEG_SIZE,  # p_filesz
        CAVE_SEG_SIZE,  # p_memsz
        0x1000,         # p_align
    ]

    # Remove duplicate PT_NOTE and insert new RX PT_LOAD right after the last existing PT_LOAD
    # so all PT_LOAD headers stay strictly sorted by ascending p_vaddr (Bionic requirement).
    phdrs.pop(dup_note_idx)
    last_load_idx = max(i for i, ph in enumerate(phdrs) if ph[0] == 1)
    phdrs.insert(last_load_idx + 1, new_rx_phdr)
    assert len(phdrs) == e_phnum

    # Verify PT_LOAD monotonic ascending vaddr invariant
    load_vaddrs = [ph[3] for ph in phdrs if ph[0] == 1]
    assert load_vaddrs == sorted(load_vaddrs) and len(set(load_vaddrs)) == len(load_vaddrs)

    for i, ph in enumerate(phdrs):
        struct.pack_into("<IIQQQQQQ", buf, e_phoff + i * e_phentsize, *ph)

    # 5. Patch Hook 1: PrecompositedPanelController::Update @ 0x486dd10 (2x-4K supersampling)
    struct.pack_into(
        "<6I",
        buf,
        HOOK_PRECOMP_VA,
        0x2A1303E0,                              # mov w0, w19
        0x2A1603E1,                              # mov w1, w22
        encode_bl(HOOK_PRECOMP_VA + 8, precomp_va),
        0x2A0003F8,                              # mov w24, w0
        0xD360FC17,                              # lsr x23, x0, #32
        0xD503201F,                              # nop
    )

    # 6. Patch Hook 2: PanelRenderer::UpdateMesh(int) @ 0x495cc20 (adaptive 100-seg cylindrical mesh)
    struct.pack_into("<I", buf, HOOK_MESH_VA, encode_bl(HOOK_MESH_VA, mesh_va))

    # 7. Patch Hook 3: PanelCollider::HasIntersection @ 0x48eefe8 (bit-exact curved raycast collider)
    struct.pack_into("<I", buf, HOOK_COLLIDER_VA, encode_bl(HOOK_COLLIDER_VA, collider_va))

    # 8. Patch Hook 4: PanelRenderer::Update @ 0x495b6d4 (live hot-reload & dynamic depth adaptation)
    struct.pack_into("<I", buf, HOOK_UPDATE_VA, encode_bl(HOOK_UPDATE_VA, update_va))

    with open(out_so_path, "wb") as f:
        f.write(buf)
    return bytes(buf)


def detect_puck_serial(explicit_serial=None):
    if explicit_serial:
        return explicit_serial
    out = subprocess.check_output(["adb", "devices", "-l"], text=True)
    for line in out.splitlines():
        if "axrpuck" in line or "Android_XR_Puck" in line:
            return line.split()[0]
    raise RuntimeError("XREAL Aura Puck not found in 'adb devices -l'. Pass --serial <id>.")


def pull_stock_spaceflinger(serial, dest_dir):
    os.makedirs(dest_dir, exist_ok=True)
    local_so = os.path.join(dest_dir, "libspaceflinger_jni_vulkan.so")
    adb = ["adb", "-s", serial]
    subprocess.check_call(
        adb
        + [
            "shell",
            'su -c "'
            'if [ -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so ]; then '
            '  cp -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so /data/local/tmp/_stock_sf.so; '
            'else '
            '  cp -f /system_ext/lib64/libspaceflinger_jni_vulkan.so /data/local/tmp/_stock_sf.so; '
            'fi; chmod 644 /data/local/tmp/_stock_sf.so"',
        ]
    )
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_sf.so", local_so])
    subprocess.call(adb + ["shell", "rm -f /data/local/tmp/_stock_sf.so"])
    return local_so


def build_module(
    stock_so_path,
    out_dir,
    cave_blob=SF_HOOKS_BLOB,
    precomp_va=ENTRY_PRECOMP_VA,
    mesh_va=ENTRY_MESH_VA,
    collider_va=ENTRY_COLLIDER_VA,
    update_va=ENTRY_UPDATE_VA,
):
    os.makedirs(out_dir, exist_ok=True)
    patched_so_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
    patched_bytes = patch_spaceflinger_so(
        stock_so_path,
        patched_so_path,
        cave_blob=cave_blob,
        precomp_va=precomp_va,
        mesh_va=mesh_va,
        collider_va=collider_va,
        update_va=update_va,
    )

    module_prop = (
        "id=xreal_spaceflinger_mods\n"
        "name=XREAL Aura SpaceFlinger 4K Supersampling & Adaptive Curved Panels\n"
        "version=v2.0.0\n"
        "versionCode=200\n"
        "author=AuraHacks\n"
        "description=Adaptive distance/width cylindrical curved panels (0%-150% wrap strength), "
        "per-window independent overrides (Auto/Flat/Custom) with live hot-reload, exact curved "
        "raycast hit-testing, and 2x-4K panel precomposition supersampling.\n"
    )

    customize_sh = """#!/system/bin/sh
ui_print "******************************************************"
ui_print " XREAL Aura SpaceFlinger Mods v2.0 (Zero-Brick)"
ui_print " Adaptive Curvature + Per-Window Override + 4K SS"
ui_print "******************************************************"

mkdir -p /data/adb/spaceflinger_mods_backup /data/adb/aurahacks
if [ ! -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so ]; then
  if ! grep -q "/system_ext/lib64/libspaceflinger_jni_vulkan.so" /proc/mounts 2>/dev/null; then
    cp -f /system_ext/lib64/libspaceflinger_jni_vulkan.so /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so
    ui_print "- Saved stock libspaceflinger_jni_vulkan.so backup"
  fi
fi

set_perm "$MODPATH/system/bin/xr-panel" 0 0 0755
if [ -d /data/adb/ksu/bin ]; then
  ln -sf "/data/adb/modules/xreal_spaceflinger_mods/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
fi
ui_print "- Installed! Reboot Puck or remount, then tune live via Quick Settings or 'xr-panel'."
"""

    post_fs_data_sh = """#!/system/bin/sh
MODDIR="${0%/*}"
LOG="$MODDIR/mount.log"

[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0

{
  echo "=== xreal_spaceflinger_mods v2.0 post-fs-data ($(date)) ==="
  if [ -d /data/adb/ksu/bin ] && [ -x "$MODDIR/system/bin/xr-panel" ]; then
    ln -sf "$MODDIR/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
  fi

  # Restore persisted SpaceFlinger settings into SELinux-readable debug.aurahacks.* before SystemUI boots
  CONF="/data/adb/aurahacks/panel.conf"
  STR="85"
  ASP="1.50"
  SS="2.0"
  if [ -f "$CONF" ]; then
    while IFS='=' read -r k v; do
      case "$k" in
        strength) [ -n "$v" ] && STR="$v" ;;
        min_aspect) [ -n "$v" ] && ASP="$v" ;;
        supersample) [ -n "$v" ] && SS="$v" ;;
      esac
    done < "$CONF"
  fi
  setprop debug.aurahacks.curve_str "$STR"
  setprop debug.aurahacks.curve_asp "$ASP"
  setprop debug.aurahacks.panel_ss "$SS"
  setprop debug.aurahacks.panel_ver "1"
  echo "Restored debug.aurahacks.*: str=$STR asp=$ASP ss=$SS"

  SRC="$MODDIR/files/libspaceflinger_jni_vulkan.so"
  DST="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
  if [ -f "$SRC" ] && [ -f "$DST" ]; then
    chown 0:0 "$SRC"
    chmod 0644 "$SRC"
    chcon u:object_r:system_lib_file:s0 "$SRC"
    mount --bind "$SRC" "$DST"
    echo "Bind-mounted $SRC -> $DST (rc=$?)"
  fi
} >"$LOG" 2>&1
"""

    uninstall_sh = """#!/system/bin/sh
rm -f /data/adb/ksu/bin/xr-panel
"""

    xr_panel_cli = r"""#!/system/bin/sh
set -eu
MOD_DIR="/data/adb/modules/xreal_spaceflinger_mods"
DST="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
CONF_DIR="/data/adb/aurahacks"
CONF_FILE="$CONF_DIR/panel.conf"
OV_FILE="$CONF_DIR/panel_overrides.conf"

mkdir -p "$CONF_DIR" 2>/dev/null || true

cmd="${1:-status}"
arg2="${2:-}"
arg3="${3:-}"

bump_ver() {
  V=$(getprop debug.aurahacks.panel_ver)
  case "$V" in
    ''|*[!0-9]*) V=1 ;;
  esac
  V=$((V + 1))
  setprop debug.aurahacks.panel_ver "$V"
}

save_global_conf() {
  STR=$(getprop debug.aurahacks.curve_str)
  ASP=$(getprop debug.aurahacks.curve_asp)
  SS=$(getprop debug.aurahacks.panel_ss)
  cat > "$CONF_FILE" <<EOF_CONF
strength=${STR:-85}
min_aspect=${ASP:-1.50}
supersample=${SS:-2.0}
EOF_CONF
}

lookup_pkg_override() {
  pkg="$1"
  [ -f "$OV_FILE" ] || return 1
  val=$(awk -F'=' -v p="$pkg" '$1 == p {print $2; exit}' "$OV_FILE" 2>/dev/null || true)
  [ -n "$val" ] && echo "$val" && return 0
  return 1
}

sync_task_overrides() {
  OV1=""
  OV2=""
  TASKS=$(am stack list 2>/dev/null | grep -E "taskId=[0-9]+:" || true)
  OLD_IFS="$IFS"
  IFS='
'
  for line in $TASKS; do
    tid=$(echo "$line" | sed -n 's/.*taskId=\([0-9][0-9]*\):.*/\1/p')
    pkg=$(echo "$line" | sed -n 's/.*taskId=[0-9][0-9]*:[[:space:]]*\([^/[:space:]]*\)\/.*/\1/p')
    [ -z "$tid" ] && continue
    val=""
    if [ -n "$pkg" ]; then
      val=$(lookup_pkg_override "$pkg" || true)
    fi
    if [ -z "$val" ]; then
      val=$(lookup_pkg_override "task:$tid" || true)
    fi
    if [ -n "$val" ]; then
      pair="${tid}:${val}"
      if [ ${#OV1} -eq 0 ]; then
        OV1="$pair"
      elif [ $((${#OV1} + 1 + ${#pair})) -le 90 ]; then
        OV1="${OV1},${pair}"
      elif [ ${#OV2} -eq 0 ]; then
        OV2="$pair"
      elif [ $((${#OV2} + 1 + ${#pair})) -le 90 ]; then
        OV2="${OV2},${pair}"
      fi
    fi
  done
  IFS="$OLD_IFS"
  setprop debug.aurahacks.curve_ov "$OV1"
  setprop debug.aurahacks.curve_ov2 "$OV2"
  bump_ver
}

show_status() {
  echo "=== AuraHacks SpaceFlinger Panel Mods v2.0 ==="
  if grep -q "$DST" /proc/mounts 2>/dev/null; then
    echo "Bind-mount    : ACTIVE ($DST)"
  else
    echo "Bind-mount    : INACTIVE (stock)"
  fi
  VER=$(getprop debug.aurahacks.panel_ver)
  SS=$(getprop debug.aurahacks.panel_ss)
  STR=$(getprop debug.aurahacks.curve_str)
  ASP=$(getprop debug.aurahacks.curve_asp)
  OV1=$(getprop debug.aurahacks.curve_ov)
  OV2=$(getprop debug.aurahacks.curve_ov2)
  echo "Config ver    : ${VER:-0}"
  echo "Wrap strength : ${STR:-85 (default)}% (0=flat, 100=R==D eye-centered, max 150)"
  echo "Min aspect    : ${ASP:-1.50 (default)} (1.85=uw, 1.50=16:10+, 0=all)"
  echo "Supersample   : ${SS:-2.0 (default)}x (clamped 4096x4096)"
  echo "Live overrides: ${OV1:-none}${OV2:+,$OV2}"
  if [ -f "$OV_FILE" ] && [ -s "$OV_FILE" ]; then
    echo "Saved rules   :"
    sed 's/^/  /' "$OV_FILE"
  fi
}

list_tasks() {
  echo "=== Active Home Space Tasks ==="
  TASKS=$(am stack list 2>/dev/null | grep -E "taskId=[0-9]+:" || true)
  OLD_IFS="$IFS"
  IFS='
'
  for line in $TASKS; do
    tid=$(echo "$line" | sed -n 's/.*taskId=\([0-9][0-9]*\):.*/\1/p')
    pkg=$(echo "$line" | sed -n 's/.*taskId=[0-9][0-9]*:[[:space:]]*\([^/[:space:]]*\)\/.*/\1/p')
    b=$(echo "$line" | sed -n 's/.*bounds=\(\[[0-9,]*\]\[[0-9,]*\]\).*/\1/p')
    vis=$(echo "$line" | sed -n 's/.*visible=\([a-z]*\).*/\1/p')
    [ -z "$tid" ] && continue
    ov=$(lookup_pkg_override "$pkg" || lookup_pkg_override "task:$tid" || echo "auto")
    printf "  task=%-4s vis=%-5s ov=%-6s bounds=%-22s pkg=%s\n" "$tid" "$vis" "$ov" "$b" "$pkg"
  done
  IFS="$OLD_IFS"
}

case "$cmd" in
  status)
    show_status
    ;;
  strength|curve)
    case "$arg2" in
      off|flat) setprop debug.aurahacks.curve_str 0 ;;
      "") echo "Usage: xr-panel strength <0..150 | off>"; exit 1 ;;
      *) setprop debug.aurahacks.curve_str "$arg2" ;;
    esac
    save_global_conf
    bump_ver
    show_status
    ;;
  aspect)
    case "$arg2" in
      all) setprop debug.aurahacks.curve_asp 0 ;;
      16:10|1610|wide) setprop debug.aurahacks.curve_asp 1.50 ;;
      uw|ultrawide) setprop debug.aurahacks.curve_asp 1.85 ;;
      "") echo "Usage: xr-panel aspect <uw | 16:10 | all | ratio>"; exit 1 ;;
      *) setprop debug.aurahacks.curve_asp "$arg2" ;;
    esac
    save_global_conf
    bump_ver
    show_status
    ;;
  supersample|ss)
    case "$arg2" in
      off|stock) setprop debug.aurahacks.panel_ss 1.0 ;;
      "") echo "Usage: xr-panel supersample <1.0..3.0 | off>"; exit 1 ;;
      *) setprop debug.aurahacks.panel_ss "$arg2" ;;
    esac
    save_global_conf
    bump_ver
    show_status
    ;;
  override|ov)
    if [ -z "$arg2" ] || [ -z "$arg3" ]; then
      echo "Usage: xr-panel override <package_name | taskId> <auto | flat | 0..150>"
      exit 1
    fi
    key="$arg2"
    case "$key" in
      *[!0-9]*) ;;
      *) key="task:$key" ;;
    esac
    touch "$OV_FILE"
    TMP_OV="$OV_FILE.tmp"
    awk -F'=' -v k="$key" '$1 != k && NF >= 2 {print $0}' "$OV_FILE" > "$TMP_OV" || true
    case "$arg3" in
      auto|clear|del|rm) ;;
      flat|off) echo "$key=0" >> "$TMP_OV" ;;
      *) echo "$key=$arg3" >> "$TMP_OV" ;;
    esac
    mv -f "$TMP_OV" "$OV_FILE"
    sync_task_overrides
    show_status
    ;;
  sync-tasks|sync)
    sync_task_overrides
    show_status
    ;;
  tasks)
    list_tasks
    ;;
  restore-stock)
    echo "Disabling xreal_spaceflinger_mods and restoring stock SpaceFlinger..."
    touch "$MOD_DIR/disable" 2>/dev/null || true
    umount "$DST" 2>/dev/null || true
    killall com.android.systemui 2>/dev/null || true
    echo "Stock SpaceFlinger restored!"
    ;;
  *)
    echo "Usage: xr-panel <status | strength <0..150|off> | aspect <uw|16:10|all|ratio> | supersample <1.0..3.0|off> | override <pkg|tid> <auto|flat|0..150> | tasks | sync-tasks | restore-stock>"
    exit 1
    ;;
esac
"""

    zip_path = os.path.join(out_dir, "xreal_spaceflinger_mods.zip")
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("module.prop", module_prop)
        zf.writestr("customize.sh", customize_sh)
        zf.writestr("post-fs-data.sh", post_fs_data_sh)
        zf.writestr("uninstall.sh", uninstall_sh)
        zf.writestr("system/bin/xr-panel", xr_panel_cli)
        zf.writestr("files/libspaceflinger_jni_vulkan.so", patched_bytes)

    print("=== SPACEFLINGER MODS v2.0 MODULE PACKAGED ===")
    print(f"Module ZIP : {zip_path} ({os.path.getsize(zip_path):,} B)")
    print(f"Patched SO : {patched_so_path} ({len(patched_bytes):,} B)")
    print(f"SHA-256 SO : {hashlib.sha256(patched_bytes).hexdigest()}")
    print("ALL_SPACEFLINGER_ASSERTIONS_PASSED")
    return zip_path


def main():
    ap = argparse.ArgumentParser(description="Build zero-brick XREAL Aura SpaceFlinger v2.0 KernelSU module")
    ap.add_argument("--pull", action="store_true", help="Pull stock libspaceflinger_jni_vulkan.so from connected rooted Puck")
    ap.add_argument(
        "--stock-so",
        default=os.path.join(REPO_ROOT, "research_dump/libspaceflinger_jni_vulkan.so"),
        help="Path to unmodified stock libspaceflinger_jni_vulkan.so",
    )
    ap.add_argument("--ndk-bin", default=None, help="Optional NDK llvm bin dir to recompile sf_hooks.c from source")
    ap.add_argument("--serial", default=None, help="Specific ADB device serial (optional)")
    ap.add_argument("--install", action="store_true", help="Push & install module via KernelSU ksud after building")
    args = ap.parse_args()

    cave_blob = SF_HOOKS_BLOB
    precomp_va, mesh_va, collider_va, update_va = (
        ENTRY_PRECOMP_VA,
        ENTRY_MESH_VA,
        ENTRY_COLLIDER_VA,
        ENTRY_UPDATE_VA,
    )
    if args.ndk_bin:
        print(f"=== Recompiling sf_hooks.c via {args.ndk_bin} ===")
        cave_blob, precomp_va, mesh_va, collider_va, update_va = compile_sf_hooks_from_source(args.ndk_bin)
        print(f"Compiled {len(cave_blob)} B (SHA256={hashlib.sha256(cave_blob).hexdigest()})")

    stock_so = args.stock_so
    serial = None
    if args.pull or not os.path.exists(stock_so):
        serial = detect_puck_serial(args.serial)
        print(f"=== Pulling stock libspaceflinger_jni_vulkan.so from Puck ({serial}) ===")
        stock_so = pull_stock_spaceflinger(serial, os.path.join(REPO_ROOT, "research_dump"))

    zip_path = build_module(stock_so, SCRIPT_DIR, cave_blob, precomp_va, mesh_va, collider_va, update_va)

    if args.install:
        serial = serial or detect_puck_serial(args.serial)
        adb = ["adb", "-s", serial]
        print(f"\n=== Installing {os.path.basename(zip_path)} on Puck ({serial}) ===")
        subprocess.check_call(adb + ["push", zip_path, "/data/local/tmp/xreal_spaceflinger_mods.zip"])
        subprocess.check_call(
            adb
            + [
                "shell",
                'su -c "/data/adb/ksud module install /data/local/tmp/xreal_spaceflinger_mods.zip '
                '&& chmod 755 /data/adb/modules_update/xreal_spaceflinger_mods/system/bin/xr-panel"',
            ]
        )
        print("Installed! Reboot Puck or hot-remount, then run 'xr-panel status'.")


if __name__ == "__main__":
    main()
