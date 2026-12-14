#!/usr/bin/env python3
"""
Zero-brick XREAL Aura SpaceFlinger v2.1 KernelSU Module Builder:
  1. Adaptive Distance & Size Curvature Engine (Wrap Strength 0%..150%, R == D @ 100%,
     smoothstep width fade-in, 135 deg max wrap clamp, exact PanelRenderer <-> PanelCollider sync)
  2. Per-Window Independent Override (Auto / Force Flat / Custom Wrap %, keyed by TaskId & Package)
  3. Live Hot-Reload via PanelRenderer::Update hook (zero SystemUI restart or window resize needed)
  4. 2x-4K Precomposition Supersampling (1.0x..3.0x clamped 4096x4096)
  5. 3D Two-Hand Double-Clap Hand Tracking Mute/Unmute Toggle (clean MOUSE lock, hides 3D glow & gnav, no head cursor)

No proprietary vendor binaries are stored in this repository. Run with `--pull`
to extract stock `/system_ext/lib64/libspaceflinger_jni_vulkan.so` directly from
your own rooted XREAL Aura Puck, patch it locally, and package `xreal_spaceflinger_mods.zip`.

Runtime controls via `xr-panel` CLI (SELinux-clean `debug.aurahacks.*` + persistent `/data/adb/aurahacks/{panel,hand}.conf`):
  xr-panel status
  xr-panel strength 100         # 100% eye-centered equidistant wrap (R == D)
  xr-panel strength 135         # Strong immersive wrap (0 = flat, max 150)
  xr-panel aspect 16:10         # uw (1.85) | 16:10 (1.50) | all (0)
  xr-panel supersample 2.0      # 1.0..3.0x (clamped 4096x4096)
  xr-panel override <pkg|tid> <auto|flat|0..150>
  xr-panel tasks                # List live Home Space windows & active overrides
  xr-panel sync-tasks           # Sync saved package overrides to live TaskIds
  xr-panel hand <on|off>        # Mute/unmute hand tracking + 3D glow + palm gnav (locks MOUSE, no head cursor)
  xr-panel clap <on|off>        # Enable/disable 3D two-hand double-clap hand toggle (default: on)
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
ENTRY_CLAP_VA = 0x4D4A110
ENTRY_INPUT_VA = 0x4D4A3B4
ENTRY_HANDDRAW_VA = 0x4D4A438
ENTRY_GNAV_VA = 0x4D4A450
ENTRY_WM_ONGOING_VA = 0x4D4A46C
ENTRY_WM_HOVER_VA = 0x4D4A4A8

HOOK_PRECOMP_VA = 0x486DD10
HOOK_PRECOMP_ORIG_INSN = 0x7140067F   # cmp w19, #0x1000
HOOK_MESH_VA = 0x495CC20
HOOK_MESH_ORIG_INSN = 0x940D8680      # bl CreateSplitPanelMesh@plt
HOOK_COLLIDER_VA = 0x48EEFE8
HOOK_COLLIDER_ORIG_INSN = 0x940F4B8C  # bl hasRayInputIntersection@plt
HOOK_UPDATE_VA = 0x495B6D4
HOOK_UPDATE_ORIG_INSN = 0x940D8B13    # bl MeshRenderer::GetPrimitiveCount@plt
HOOK_CLAP_VA = 0x48AF638
HOOK_CLAP_ORIG_INSN = 0x94103F9C      # bl Axrif_UpdateHandsSourceState@plt
HOOK_INPUT_VA = 0x48DE6B8
HOOK_INPUT_ORIG_INSN = 0x940F8B3E     # bl HandleInputModeChanges@plt
HOOK_HANDDRAW_VA = 0x4AA91F0
HOOK_HANDDRAW_ORIG_INSN = 0x94088212  # bl HandRenderer::SetDrawMode@plt
HOOK_GNAV_VA = 0x4900928
HOOK_GNAV_ORIG_INSN = 0x940F0704      # bl GestureNavigationInput::getIsGnavDisplayed@plt
HOOK_WM_ONGOING_VA = 0x48C13A8
HOOK_WM_ONGOING_ORIG_INSN = 0xD63F0100  # blr x8 (InputFlingerProxy::addPointer ongoing)
HOOK_WM_HOVER_VA = 0x48C1930
HOOK_WM_HOVER_ORIG_INSN = 0xD63F0100    # blr x8 (InputFlingerProxy::addPointer hover/down)

# Duplicate PT_NOTE at PHDR[11] mirrors PHDR[9] GNU_PROPERTY (vaddr=0x318, filesz=0x20)
DUP_NOTE_VADDR = 0x318
DUP_NOTE_SIZE = 0x20

# Precompiled freestanding ARM64 code blob from sf_hooks.c v2.2 (7800 bytes, zero .data/GOT relocs, BTI-clean).
# Verified SHA-256: 0451705cbad9b4735e5f1463905cceb484bed4ad2b144649b5a4cf5b79d7567f
SF_HOOKS_HEX = (
    "5f2403d5fe0f1ef8f44f01a9f403002a1f040071e0031faa2b040054f303012a"
    "3f040071cb0300544f0100942e010094e8ffffd000102e1e6202221e01014cbd"
    "08b0a8522020201e004c211e0110211e0020211e21cc201e8002221e2008201e"
    "2108221e0201271e0020221e20d4221e0d0100540201271e4318201e4218211e"
    "6020221e624c221e0008221e2108221e0800381e2900381e008109aaf44f41a9"
    "fe0742f8c0035fd65f2403d55f2403d5e20308aae30314aae403132a42010014"
    "5f2403d55f2403d5fd7bbba9e00701a9e20f02a9e41703a9e61f04a9e00317aa"
    "e10302aa3b020094e61f44a9e41743a9e20f42a9e00741a9fd7bc5a847dffd17"
    "5f2403d55f2403d5e10313aae20300145f2403d5fe5fbda9f65701a9f44f02a9"
    "f30301aaf40300aa0f010094f50300aaaf040094e8fffff008794c39e8010035"
    "e8fffff008650c912a00805209114039030140391f2003d5a1e80010020000b0"
    "42f431913f010071800080520a150039e4179f1a45aefd97f7fffff0f6fffff0"
    "b30700b4e8fffff008754c3948070035680240390807003468124039c8060034"
    "68c24339880600346202502d080000b006f54bbd0108201e4304021f618a40bd"
    "230c011f6020261ead060054637241bd656e41bd6408231ea710051f647641bd"
    "871c041fe020261ead050054e8fffff0091143b9bf02096be40400540038231e"
    "4238251e090000b02138241e0008201e4000021f2000011f21cd4bbd0020211e"
    "6d000054e9fffff0350903b9eafffff04a310c910020211e490140b94b314039"
    "a402094be9d79f1a9f100e716089417a29818b1a3f090071c00600543f050071"
    "00040054290700350020211e4d0100542e000014e8624c391f09007103010054"
    "e8fffff0080d43b9a802084b1f150e7163000054e9031f2ae9620c39730100b4"
    "c8664c3928010034689205917f0200397f1200397f3202397fc203397fe20539"
    "7f3e00f91f0100f9e00314aae10313aaf44f42a9f65741a9fe5fc3a873d4fd17"
    "080000b001bd4bbd0020211ee5010054e8fffff0080943b9a802084b1f090771"
    "a8fcff54433540391f2003d501db0010020000b04240309180008052550100b9"
    "daadfd972200001429008052dbffff17080000b001c54bbd0020211e8d030054"
    "69008052d5ffff170a0000b041bd4bbd0020211e25faff543f0d0071e1f9ff54"
    "890802513f090c7168f9ff54c9664c3923010052c3660c3983000035e9fffff0"
    "2a0080522a690c39a97217111f2003d5e1d60010020000b042a4339180008052"
    "091103b9b9adfd97bbffff1749008052baffff175f2403d5fe4fbfa9f30300aa"
    "fcdbfd976800009409040094e8fffff009654c39680640b9490100341f310071"
    "89008052080200542a0080524821c81a8a0282521f010a6ac10100540a000014"
    "e9fffff02a694c394a0100341f1d00713f690c3929008052600000541f110071"
    "8100005428008052690600b968a60039fe4fc1a8c0035fd65f2403d5e8fffff0"
    "08654c391f01007121009f1a7bfdfd175f2403d5e8fffff008654c3968000034"
    "e0031f2ac0035fd634e0fd175f2403d55f2403d5e9230091fd7bbca9e00701a9"
    "e22302a9e91b00f900013fd6e01b40f9e11b40b9e21340f9230080522e040094"
    "fd7bc4a8c0035fd65f2403d55f2403d5e9430091fd7bbca9e00701a9e22302a9"
    "e91b00f900013fd6e01b40f9e11b40b9e21340f9030080521f040094fd7bc4a8"
    "c0035fd65f2403d5fe4fbfa9e8fffff0f30300aa08954c3968020036d30000b4"
    "e8fffff0089541f9680208cb1fc900f163010054e8fffff0000000b000383491"
    "21008052139501f97c040094e8ffffd008054cb91f00086b21010054fe4fc1a8"
    "c0035fd6000000b0003834912100805272040094e8fffff0139501f9fe4fc1a8"
    "8e0400145f2403d5ff8300d1e103009120008052fffb00a9ff0300f9352dfe97"
    "e803002ae0031faa88010035699b86d2e80740f90b7d8052c9f6baf249d0dbf2"
    "6963e8f2087d499be90340f90afd529348fd488b20210b9bfe0b40f9ff830091"
    "c0035fd65f2403d5ff8303d1e85300fdfe5700f9f85f0ba9f803042af70303aa"
    "f6570ca9f50301aaf44f0da9f30302aaf40300aadcffff97f60300aabaffff97"
    "08008012a006402dff23132908f8a752e1730291e87f122908f0a752e2630291"
    "e3530291e4430291e5330291e6230291e7e30191e00317aaff231129ff8300b9"
    "ff3f00f96d0000940840201e370600b418060035e00240b9ba00009408a04039"
    "68000034000c40bd0200001400103e1ee48b40bde39f40b9090000b0161800f9"
    "0238241e030400b9e83f40f90810012de183522d080c00f9e88340b94340211e"
    "4820201e0004022d624c221e23ed4bbde9ffffd029054cb90824042928008052"
    "4020231e08a000394d020054080000b002fd4bbd0020221ecb010054e38b512d"
    "00c0221e21c0221e84c0221e05c1221e1f2003d5c1bb0010020000b042a03291"
    "42c0221e63c0221e80008052dfacfd970821201ec902005400e4006fe8031faa"
    "e92300912069a83c084100911fc101f1a1ffff54a01e40bda86640390820201e"
    "0d0200540802003428008052a00240fd890c8052e8730039e823009108710091"
    "e00700fde82300bd11000014e80313aae00314aae10315aaaacffd9718000014"
    "48feff34e8e29652e9230091281aa772000d040ee84d82526850b772e81b00b9"
    "2851009149008052e00700fd2a008052e93b00b9f52300910a010039e80313aa"
    "e00314aae10315aa00102e1e01102e1e02102e1e2200805298cffd97f44f4da9"
    "fe5740f9f6574ca9e85340fdf85f4ba9ff830391c0035fd65f2403d5ff4302d1"
    "edb3016d0c40201e0000c03de0030091ee0b00fdebab026d2b40201ee9a3036d"
    "fe2700f9fa6705a9f90301aaf85f06a9f70303aaf80302aaf65707a9f50305aa"
    "f60304aaf44f08a9f30307aaf40306aae003803db7000094fa03002ae0030091"
    "2ca1fd97e00300910840201e2940201e4a40201e97acfd970140211e0820201e"
    "080000b0e0030091204c201e0190261e0020211e01d94bbd08d4211e01102e1e"
    "2e4c201ecd092c1ecc092b1e550100940b40201ea041201ee0031a2a8141201e"
    "6241201e8a010094590000b43a0300b9580000b40d0300bd570000b4ec0200bd"
    "560000b4cb0200bd550000b4ae0200bd540000b4800200bd730000b46826002d"
    "6a0a00bd01182e1e02e4002f0820201ef44f48a9fe2740f9f65747a9ee0b40fd"
    "f85f46a9fa6745a9e9a3436debab426dedb3416d20cc221eff430291c0035fd6"
    "5f2403d5e9031faae8ffffd0082130910a01098b4aa140398a0000340a6969b8"
    "5f01006b0003005429e100913f011cf101ffff54e9031faaeaffffd04ac13091"
    "4b8543388b010034290500913f8100f181ffff54eafffff00c0780524b3d44b9"
    "691140926b0500112c21ac9b4b3d04b99fa100390a07805228210a9b000100b9"
    "020000140801098be00308aac0035fd65f2403d5c00900b4a10900b40820201e"
    "61090054200040fd080000b001e8a00e02f8a02e401ca12e02d4200e000546fd"
    "01e4a22e00e4002f283c0c0e2900261e2801082ac8070037ffc300d1fe4f02a9"
    "f30300aae203803dcffeff97aefeff976002c03de0430091e007803d3d000094"
    "00e4002f1f080031e0050054e503c03df303002a1f040071cb030054090000b0"
    "0a0000b0e8031faa20dd4bbd41014cbde9ffffd0292130912a01088b4ba14039"
    "2b0200344a0540b95f01136bc10100542a01088b431140bd6020251e62cc251e"
    "4020201e0d0100546338251e4208211e6440211e6820201e834c231e6020221e"
    "8902005408e100911f011cf161fdff54e0430091cb000094e303c03d0240201e"
    "e003132a61040c5e6040201e0001009401102e1e02e4002f0820201e2118201e"
    "20cc221efe4f42a9ffc30091c0035fd62801088b00102e1e02e4002f010d40bd"
    "0018211e2820201e00cc221ef6ffff175f2403d5201600b4080440f9e81500b4"
    "ff8301d10000c03df85f03a957018052f65704a9150000b0b5723691f44f05a9"
    "f3031f2a140000b0949e3091160000b0d66e3991180000b018a33491fe1300f9"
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
    "000200541f000071cc010054e04300919e9afd97e00700a9210100b4e0030091"
    "a09afd97c0000034e003c03d730600117f1a0071e007803d61edff5400008012"
    "f44f45a9fe1340f9f65744a9f85f43a9ff830191c0035fd600008012c0035fd6"
    "5f2403d5ff8301d1e923046d08102f1eeb2b036dfe4f05a9e00500b4080440f9"
    "f30300aa880500b4e00313aab99ffd97680640f9080500b4000140f9c00400b4"
    "080040f9880400b4083940f9480400b40940201e2b40201e4a40201e00013fd6"
    "a00300b4e84300910e9cfd97e81340f9280300b40001c03de003803de80740f9"
    "a80200b4e0030091a29ffd976139211e2039201e080000b04239221e2108211e"
    "0004001f01dd4bbd4000021f0020211e24010054080000b000c0211e01f94bbd"
    "0020211e204c201e0110231e0020211e28cc201e0041201efe4f45a9e923446d"
    "eb2b436dff830191c0035fd65f2403d503e4002f1f080031610000546040201e"
    "c0035fd6080000b004fd4bbd0020241e64ffff54080000b004c94bbd2020241e"
    "e4feff54e8fffff01f040071043143bdab030054e8fffff0083943b91f050071"
    "2b030054e9fffff0293d43b93f01006b01010054e8fffff0044143bd01102c1e"
    "8020211ec9fcff54e8031f2a19000014e9031faa0a0500d1ebfffff06b110d91"
    "5f0109eb000100546c8540b8290500919f01006b61ffff5464c15fbc3f0108eb"
    "e3fdff5405102c1e8020251e89faff54e8fffff0053543bd28008052a820201e"
    "8d0000540118211e2020251e84f9ff54090000b003e4002f06102e1e21b94bbd"
    "090000b00710301e25e14bbd090000b00128211e2118251e2820201e614c211e"
    "2020261ec1cc211e0610211e1f0100713008211e2118071f060a211e21e54bbd"
    "0900009027dd4bbd8408271ec504051fc51c251ea408241e8020271e04f6ff54"
    "0800009003f94bbd0800009005d14bbd8841a8524020231e0018251e624c221e"
    "0310231e4020231e62cc221e4218241e0020211e204c201e0101271e4020201e"
    "004c221e02e4002f0020211e43cc201e9bffff175f2403d5ff0302d1ec1300fd"
    "eb2b036de923046dfe5f05a9f65706a9f44f07a9e00300b4f40301aa99ccfd97"
    "f30300aa940300b4730300b426fdff97f60300aa04fdff970800009088b641bd"
    "00d54bbd0021201e640200540800009089ba41bd00e94bbd2021201ec4010054"
    "800240b90ffeff9708a04039f50300aa48020034e9ffffb0aa2640b929054cb9"
    "5f01096bf7079f1ad60100b513000014f3031faae00313aaf44f47a9f65746a9"
    "ec1340fdfe5f45a9e923446deb2b436dff030291c0035fd637008052f60000b4"
    "a91a40f9c90209cb3fdd01f1e9969f1a3f05007101feff541f010071e8169f1a"
    "680800360041201e2141201e08008012ff23052908f8a752e1b30091e87f0129"
    "08f0a752e2a30091e3330091e4230091e5130091e6030091e7430091e00314aa"
    "ff230029ff1b00b9ff0b00f98bfdff97a8a24039280d0034a10a40bd2820201e"
    "e8d79f1a0820201ee9d79f1a2801084a080100524d0200542820201e0d020054"
    "0238211e0020211e080000900900009000cc211e4340211e4820201e624c221e"
    "23054cbdff0200714018201e02c14bbd621c221e0020221ee8c79f1ae92f40b9"
    "e02b40bde20f40bdb61a00f9a90600b9e9ffffb0ea0b40f929054cb9eb1b40b9"
    "a00a022daa0e00f9ab260429a8080034e00740bd02e4002f2820201e2008201e"
    "00cc221ea00e00bdabffff178002c03de0430091e007803d9e9efd97e0430091"
    "0b40201e2c40201e4a40201e09aafd970140211e0820201e08000090a746432d"
    "a52240bd204c201e0190261e0020211e01d94bbd0800009003dd4bbd08d4211e"
    "01102e1e204c201eb006422d0409201e2009201e8020301e86cc301e0020211e"
    "02cc211ec020231e4d0100548438301e0800009012c14bbdc608321e9040211e"
    "8820201e044e241e8020261eccf2ff548439311e6639271e4539251e4020231e"
    "8408241ec410061fa410051f0d0200540038211e0800009003c14bbd0140211e"
    "0820201e204c201e4108231e0020211ee8d79f1a070000140820201e8d010054"
    "e00314aa2545f0976bffff17e8031f2a0900009020f14bbd8020201e4cefff54"
    "28ef0737b61a00f963ffff17e82f40b9bf0600f9e02b40bde10f40bdb61a00f9"
    "a80600b9e80b40f9e91b40b9a006022da80e00f9e8ffffb008054cb9a9220429"
    "28008052a8a2003953ffff175f2403d5e8ffffd0096d4c39e8ffffd0a9000034"
    "091543b90900094b3fe90371230a0054ff8303d1001503b90000009000a43691"
    "e1030091fe6300f9f44f0da97da2fd971f040071f3031f2aeb010054e8034039"
    "f403132aa80100341fc5007133008052c00000541f510171800000541fd10171"
    "40000054f3031f2ae90740393401084a02000014f403132a0000009000bc3091"
    "e183019167a2fd971f040071e8031f2a4b010054e9834139090100343fc50071"
    "e8031f2aa00000543fd10171600000543f510171e8079f1ae9ffffd0296d0c91"
    "2a014039280900392a030034e9ffffd029714c399f02096b60030054e9ffffd0"
    "29650c91340d0039d30000352901403989000034e9ffffd02a0080522a690c39"
    "e9ffffd01f2003d5214b001002000090428c38910401005280008052e303132a"
    "33650c3959a9fd9707000014e8ffffd008650c9129008052140d003909090039"
    "13010039f44f4da9fe6340f9ff830391c0035fd65f2403d5e00a00b4ffc301d1"
    "f44f06a9f40302aafe5f04a9f65705a9a20900b4f503032af60300aaf303012a"
    "f9fbff97e8ffffd0f7ffffd0000100b4092142f9c90000b4090009cb3fe903f1"
    "62000054e02243b9090000141f0400f1e1031f2a09849f9a00000090002c3191"
    "092102f955000094e02203b91f040071ab060054e00316aa56fdff97e82243b9"
    "1f00086b0106005488624039800a40fd2a488a5289124039811240fde303002a"
    "1f010071021ca04e850240b9eb079f1a3f010071860a40b9e8079f1abf020071"
    "aa2aa872e9079f1a2204186eea0301290909092ae8ffffd0f317022927050b2a"
    "09914c39e203823ce61f0329a901003701040c5e00c0221e290080521f2003d5"
    "614000100200009042f8349180008052e403132a09910c3921c0221e03a9fd97"
    "f4ffffd0884a44b91f0100716d01005413050051e1230091e003132a02058052"
    "6831fe97f44f46a9f65745a9fe5f44a9ffc30191c0035fd64100815240008052"
    "e2031f2a0101a072ac31fe97c0feff3700e4006f480080d2e1c30091a8c9aff2"
    "02028052f303002ae80fc0f20820e0f2e81b00f9e01f00fd9a31fe9780000034"
    "e003132ad3b6fd97e7ffff1768060011884a04b9e0ffff175f2403d5ffc301d1"
    "fe4f06a9f303012ae1030091bda1fd971f040071ab020054e803403968020034"
    "e803403909c100513f250071e8010054ea03002ae9030091f3031f2a290140b2"
    "4a0500d14b01805268220b1b13c10051ca0000b4281540384a0500d10cc10051"
    "9f25007129ffff54e003132afe4f46a9ffc30191c0035fd65f2403d5ffc303d1"
    "0010201ef44f0ea9f303002a0000009000103791ea6300fde9a30c6dfe6f00f9"
    "4a00009401102e1e4855a85200000090008c31910020211e204c201e0110211e"
    "0020211e28cc201e0001271e3f0000940ae4002f0820201ec862a8520101271e"
    "0000009000043991404d201e0020211e29cc201e00102f1e340000940820201e"
    "0190221ee8ffffb0e9ffffd008010cbde8ffffd0f4ffffd000000090000c3691"
    "404d201ee1830191293103bd9f3a03b90020211e2acc201e0a3503bd71a1fd97"
    "1f0400716b000054e0830191320000940000009000743791e103009169a1fd97"
    "1f0400716b000054e00300912a00009420c1221e41c1221ee8ffffb002c1221e"
    "843a43b913050cb9e8ffffd0290080521f2003d5c12d00100200009042dc3791"
    "80008052e303132a09950c396fa8fd97f44f4ea9fe6f40f9e9a34c6dea6340fd"
    "ffc30391c0035fd65f2403d5ffc301d1e1030091e83300fd0840201efe3700f9"
    "48a1fd971f040071cb000054e803403988000034e0030091aafcfd970840621e"
    "0041201efe3740f9e83340fdffc30191c0035fd65f2403d5e01300b408004039"
    "a8130034e8ffffd0093943b93f7d00712c130054f44fbfa900e4002f2d0080d2"
    "0190241e0f0000900d00c2f2e1031faae2e94bbd0a0400912b00c0d22c008052"
    "0d00e1f24e018052efffffd0ef010d91d062a852f1ffffd031f20c91227c4093"
    "217c60d34404001145080011e30302aa06686338dfac0071cd000054dfb00071"
    "c0000054dfec0071800000540a000014df800071e10000546304009121000b8b"
    "4204001184040011a5040011f1ffff17060e003421fc609307686138f3e80051"
    "7f2a0031e3040054e1031f2a211c0e1b47696338e603042af403052a63040091"
    "42040011e4c00051a504001121c000519f280071c4040011a3feff547f2a0031"
    "03030054ffe8007160000054fff40071810200544304001103e4002f04c86338"
    "85c00051bf240071e802005442c1348b83c00051441440386400221ec6040011"
    "83c000517f2800716310011f23ffff54c304001125008052e203062a0b000014"
    "617c4093026861388321c29a5fec007162000d8a449840fa4107005421040091"
    "f9ffff17e5031f2a9fb8007161020054427c4093430800910268633844c00051"
    "9f240071a80100544440201e4401038b42c00051630400114500221e82144038"
    "45c00051bf280071a30c041f8408221e03ffff5425008052250300343f040071"
    "eb0200546820201e0402271e034c231e6020241e83cc231e3f0500712b010054"
    "e203092ae4030faa85c05fb8bf00016b40010054420400f18420009161ffff54"
    "22ce298b29050011093903b9410000b9430400bd02000014830000bd617c4093"
    "026861388321c29a5fec007162000d8a449840fa6100005421040091f9ffff17"
    "02c86138620000343f8100718befff54f44fc1a8c0035fd6cdccccbe34a2343c"
    "cdcccc3c984c953c295c0f3e9f3cac3ce4cb1640cdcc4c3ecdcc4c3d0ad7233c"
    "6666263f3333b33ecdcccc3d8fc2f53c0ad7233bbd3786356666e63ecdcccc3e"
    "ae47613e0ad7a33bcdcccc3e295c0f3e436c6170312061726d656420286d7574"
    "65643d2564290043617074696f6e0064656275672e617572616861636b732e63"
    "6c61705f746f67676c650064656275672e617572616861636b732e776d5f7461"
    "736b0064656275672e617572616861636b732e63757276655f73747200415852"
    "49462068616e647320686f6f6b2061637469766520286d757465643d25642063"
    "6c61703d256429006d657368207461736b3d256420573d252e32666d20483d25"
    "2e32666d20443d252e32666d20533d252e3266202d3e2052773d252e32666d20"
    "526c3d252e32666d00436c617020746f67676c65202d3e2068616e645f6d7574"
    "65643d25642064743d25756d730064656275672e617572616861636b732e7061"
    "6e656c5f7665720073706163652d7472616e73666f726d2d7461736b2d00776d"
    "5f686964206669727374206869743a207461736b3d2564206465763d25752070"
    "74723d25642070783d28252e31662c252e3166292062746e3d257520666c673d"
    "25750064656275672e617572616861636b732e63757276655f6f760077696e64"
    "6f772d7461736b2d0064656275672e617572616861636b732e68616e645f6d75"
    "7465640064656275672e617572616861636b732e70616e656c5f737300646562"
    "75672e617572616861636b732e63757276655f6f763200636667207625753a20"
    "7374723d252e30662525206173703d252e32662073733d252e326678206f763d"
    "25640068616e642070726f70202d3e206d757465643d256420636c61703d2564"
    "0064656275672e617572616861636b732e63757276655f617370007370616365"
    "2d726f6f742d7461736b2d00417572614861636b73534600"
)
SF_HOOKS_BLOB = bytes.fromhex(SF_HOOKS_HEX)
assert len(SF_HOOKS_BLOB) == 7800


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
                f"    *(.text.entry_clap)\n"
                f"    *(.text.entry_input)\n"
                f"    *(.text.entry_handdraw)\n"
                f"    *(.text.entry_gnav)\n"
                f"    *(.text.entry_wm_ongoing)\n"
                f"    *(.text.entry_wm_hover)\n"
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
                "--defsym=plt_handle_input_mode_changes=0x4cc13b0",
                "--defsym=plt_hand_set_draw_mode=0x4cc9a38",
                "--defsym=plt_is_gnav_displayed=0x4cc2538",
                "--defsym=plt_axrif_update_hands=0x4cbf4a8",
                "--defsym=plt_socket=0x4cd7d78",
                "--defsym=plt_connect=0x4cd7d60",
                "--defsym=plt_write=0x4cd7c40",
                "--defsym=plt_close=0x4cb9250",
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
            syms["aurahacks_axrif_update_hands"],
            syms["aurahacks_handle_input_mode"],
            syms["aurahacks_hand_set_draw_mode"],
            syms["aurahacks_is_gnav_displayed"],
            syms["aurahacks_wm_input_ongoing"],
            syms["aurahacks_wm_input_hover"],
        )


def patch_spaceflinger_so(
    stock_so_path,
    out_so_path,
    cave_blob=SF_HOOKS_BLOB,
    precomp_va=ENTRY_PRECOMP_VA,
    mesh_va=ENTRY_MESH_VA,
    collider_va=ENTRY_COLLIDER_VA,
    update_va=ENTRY_UPDATE_VA,
    clap_va=ENTRY_CLAP_VA,
    input_va=ENTRY_INPUT_VA,
    handdraw_va=ENTRY_HANDDRAW_VA,
    gnav_va=ENTRY_GNAV_VA,
    wm_ongoing_va=ENTRY_WM_ONGOING_VA,
    wm_hover_va=ENTRY_WM_HOVER_VA,
):
    """Patch stock libspaceflinger_jni_vulkan.so cleanly with appended 16KB RX PT_LOAD & 5KB .bss."""
    with open(stock_so_path, "rb") as f:
        raw = f.read()

    assert raw[:4] == b"\x7fELF" and raw[4] == 2 and raw[5] == 1, "Expected 64-bit little-endian ELF"
    assert len(cave_blob) <= CAVE_SEG_SIZE, f"Code blob overflow: {len(cave_blob)} > {CAVE_SEG_SIZE}"

    buf = bytearray(raw)

    # 1. Verify all 10 untouched stock instructions before patching (refuses double-patch!)
    for va, expected, label in (
        (HOOK_PRECOMP_VA, HOOK_PRECOMP_ORIG_INSN, "PrecompositedPanelController::Update"),
        (HOOK_MESH_VA, HOOK_MESH_ORIG_INSN, "PanelRenderer::UpdateMesh"),
        (HOOK_COLLIDER_VA, HOOK_COLLIDER_ORIG_INSN, "PanelCollider::HasIntersection"),
        (HOOK_UPDATE_VA, HOOK_UPDATE_ORIG_INSN, "PanelRenderer::Update"),
        (HOOK_CLAP_VA, HOOK_CLAP_ORIG_INSN, "AxrifInputManager::updateSourceStates"),
        (HOOK_INPUT_VA, HOOK_INPUT_ORIG_INSN, "InputTransitionManager::Update"),
        (HOOK_HANDDRAW_VA, HOOK_HANDDRAW_ORIG_INSN, "Hand::Update"),
        (HOOK_GNAV_VA, HOOK_GNAV_ORIG_INSN, "GestureNavigationInput::updateState"),
        (HOOK_WM_ONGOING_VA, HOOK_WM_ONGOING_ORIG_INSN, "InputDispatcher::dispatchOngoingGesture"),
        (HOOK_WM_HOVER_VA, HOOK_WM_HOVER_ORIG_INSN, "InputDispatcher::dispatchWithoutOngoingGesture"),
    ):
        actual = struct.unpack_from("<I", buf, va)[0]
        assert actual == expected, (
            f"Unexpected instruction at {label} ({va:#x}): got {actual:#010x}, expected {expected:#010x}"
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

    # 9. Patch Hook 5: AxrifInputManager::updateSourceStates @ 0x48af638 (AXRIF 3D double-clap & hand mute)
    struct.pack_into("<I", buf, HOOK_CLAP_VA, encode_bl(HOOK_CLAP_VA, clap_va))

    # 10. Patch Hook 6: InputTransitionManager::Update @ 0x48de6b8 (clean MOUSE lock / hand unmute)
    struct.pack_into("<I", buf, HOOK_INPUT_VA, encode_bl(HOOK_INPUT_VA, input_va))

    # 11. Patch Hook 7: Hand::Update @ 0x4aa91f0 (hide 3D hand wireframe/glow when muted)
    struct.pack_into("<I", buf, HOOK_HANDDRAW_VA, encode_bl(HOOK_HANDDRAW_VA, handdraw_va))

    # 12. Patch Hook 8: GestureNavigationInput::updateState @ 0x4900928 (mute palm Home/Back gnav)
    struct.pack_into("<I", buf, HOOK_GNAV_VA, encode_bl(HOOK_GNAV_VA, gnav_va))

    # 13. Patch Hooks 9 & 10: InputDispatcher::dispatch{Ongoing,WithoutOngoing}Gesture (WiredMirror HID forwarding)
    struct.pack_into("<I", buf, HOOK_WM_ONGOING_VA, encode_bl(HOOK_WM_ONGOING_VA, wm_ongoing_va))
    struct.pack_into("<I", buf, HOOK_WM_HOVER_VA, encode_bl(HOOK_WM_HOVER_VA, wm_hover_va))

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
    clap_va=ENTRY_CLAP_VA,
    input_va=ENTRY_INPUT_VA,
    handdraw_va=ENTRY_HANDDRAW_VA,
    gnav_va=ENTRY_GNAV_VA,
    wm_ongoing_va=ENTRY_WM_ONGOING_VA,
    wm_hover_va=ENTRY_WM_HOVER_VA,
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
        clap_va=clap_va,
        input_va=input_va,
        handdraw_va=handdraw_va,
        gnav_va=gnav_va,
        wm_ongoing_va=wm_ongoing_va,
        wm_hover_va=wm_hover_va,
    )

    module_prop = (
        "id=xreal_spaceflinger_mods\n"
        "name=XREAL Aura SpaceFlinger 4K, Adaptive Curved Panels & Double-Clap Hand Toggle\n"
        "version=v2.1.0\n"
        "versionCode=210\n"
        "author=AuraHacks\n"
        "description=Adaptive distance/width cylindrical curved panels (0%-150% wrap strength), "
        "per-window independent overrides (Auto/Flat/Custom) with live hot-reload, exact curved "
        "raycast hit-testing, 2x-4K panel supersampling, and 3D two-hand double-clap hand-tracking "
        "mute/unmute (locks MOUSE, hides 3D glow & palm gnav, no head cursor).\n"
    )

    customize_sh = """#!/system/bin/sh
ui_print "********************************************************"
ui_print " XREAL Aura SpaceFlinger Mods v2.1 (Zero-Brick)"
ui_print " Adaptive Curve + 4K SS + 3D Double-Clap Hand Toggle"
ui_print "********************************************************"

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
  echo "=== xreal_spaceflinger_mods v2.1 post-fs-data ($(date)) ==="
  if [ -d /data/adb/ksu/bin ] && [ -x "$MODDIR/system/bin/xr-panel" ]; then
    ln -sf "$MODDIR/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
  fi

  # Restore persisted SpaceFlinger settings into SELinux-readable debug.aurahacks.* before SystemUI boots
  CONF="/data/adb/aurahacks/panel.conf"
  HAND_CONF="/data/adb/aurahacks/hand.conf"
  STR="85"
  ASP="1.50"
  SS="2.0"
  HM="0"
  CT="1"
  if [ -f "$CONF" ]; then
    while IFS='=' read -r k v; do
      case "$k" in
        strength) [ -n "$v" ] && STR="$v" ;;
        min_aspect) [ -n "$v" ] && ASP="$v" ;;
        supersample) [ -n "$v" ] && SS="$v" ;;
      esac
    done < "$CONF"
  fi
  if [ -f "$HAND_CONF" ]; then
    while IFS='=' read -r k v; do
      case "$k" in
        hand_muted) [ -n "$v" ] && HM="$v" ;;
        clap_toggle) [ -n "$v" ] && CT="$v" ;;
      esac
    done < "$HAND_CONF"
  fi
  setprop debug.aurahacks.curve_str "$STR"
  setprop debug.aurahacks.curve_asp "$ASP"
  setprop debug.aurahacks.panel_ss "$SS"
  setprop debug.aurahacks.hand_muted "$HM"
  setprop debug.aurahacks.clap_toggle "$CT"
  setprop debug.aurahacks.panel_ver "1"
  echo "Restored debug.aurahacks.*: str=$STR asp=$ASP ss=$SS hand_muted=$HM clap_toggle=$CT"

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
HAND_CONF_FILE="$CONF_DIR/hand.conf"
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

save_hand_conf() {
  HM=$(getprop debug.aurahacks.hand_muted)
  CT=$(getprop debug.aurahacks.clap_toggle)
  case "$HM" in
    1*|t*|T*) HM_N=1 ;;
    *) HM_N=0 ;;
  esac
  case "$CT" in
    0*|f*|F*) CT_N=0 ;;
    *) CT_N=1 ;;
  esac
  cat > "$HAND_CONF_FILE" <<EOF_HAND
hand_muted=$HM_N
clap_toggle=$CT_N
EOF_HAND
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
  echo "=== AuraHacks SpaceFlinger Panel Mods v2.1 ==="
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
  HM=$(getprop debug.aurahacks.hand_muted)
  CT=$(getprop debug.aurahacks.clap_toggle)
  case "$HM" in
    1*|t*|T*) HM_STR="MUTED (MOUSE lock, no head cursor)" ;;
    *) HM_STR="ON (RAYCAST_HANDS)" ;;
  esac
  case "$CT" in
    0*|f*|F*) CT_STR="OFF" ;;
    *) CT_STR="ON (3D two-hand double-clap)" ;;
  esac
  echo "Config ver    : ${VER:-0}"
  echo "Wrap strength : ${STR:-85 (default)}% (0=flat, 100=R==D eye-centered, max 150)"
  echo "Min aspect    : ${ASP:-1.50 (default)} (1.85=uw, 1.50=16:10+, 0=all)"
  echo "Supersample   : ${SS:-2.0 (default)}x (clamped 4096x4096)"
  echo "Hand default  : $HM_STR (prop=${HM:-0})"
  echo "Clap toggle   : $CT_STR"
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
  hand|hands)
    CUR_HM=$(getprop debug.aurahacks.hand_muted)
    case "$arg2" in
      off|mute|0)
        device_config delete com_android_xr disable_input_transitions_framework >/dev/null 2>&1 || true
        if [ "$CUR_HM" = "1" ]; then
          setprop debug.aurahacks.hand_muted 11
        else
          setprop debug.aurahacks.hand_muted 1
        fi
        ;;
      on|unmute|1)
        device_config delete com_android_xr disable_input_transitions_framework >/dev/null 2>&1 || true
        if [ "$CUR_HM" = "0" ]; then
          setprop debug.aurahacks.hand_muted 00
        else
          setprop debug.aurahacks.hand_muted 0
        fi
        ;;
      *) echo "Usage: xr-panel hand <on | off>"; exit 1 ;;
    esac
    save_hand_conf
    show_status
    ;;
  clap)
    case "$arg2" in
      on|1) setprop debug.aurahacks.clap_toggle 1 ;;
      off|0) setprop debug.aurahacks.clap_toggle 0 ;;
      *) echo "Usage: xr-panel clap <on | off>"; exit 1 ;;
    esac
    save_hand_conf
    show_status
    ;;
  restore-stock)
    echo "Disabling xreal_spaceflinger_mods and restoring stock SpaceFlinger..."
    touch "$MOD_DIR/disable" 2>/dev/null || true
    umount "$DST" 2>/dev/null || true
    killall com.android.systemui 2>/dev/null || true
    echo "Stock SpaceFlinger restored!"
    ;;
  *)
    echo "Usage: xr-panel <status | strength <0..150|off> | aspect <uw|16:10|all|ratio> | supersample <1.0..3.0|off> | override <pkg|tid> <auto|flat|0..150> | tasks | sync-tasks | hand <on|off> | clap <on|off> | restore-stock>"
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

    print("=== SPACEFLINGER MODS v2.1 MODULE PACKAGED ===")
    print(f"Module ZIP : {zip_path} ({os.path.getsize(zip_path):,} B)")
    print(f"Patched SO : {patched_so_path} ({len(patched_bytes):,} B)")
    print(f"SHA-256 SO : {hashlib.sha256(patched_bytes).hexdigest()}")
    print("ALL_SPACEFLINGER_ASSERTIONS_PASSED")
    return zip_path


def main():
    ap = argparse.ArgumentParser(description="Build zero-brick XREAL Aura SpaceFlinger v2.1 KernelSU module")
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
    (
        precomp_va,
        mesh_va,
        collider_va,
        update_va,
        clap_va,
        input_va,
        handdraw_va,
        gnav_va,
        wm_ongoing_va,
        wm_hover_va,
    ) = (
        ENTRY_PRECOMP_VA,
        ENTRY_MESH_VA,
        ENTRY_COLLIDER_VA,
        ENTRY_UPDATE_VA,
        ENTRY_CLAP_VA,
        ENTRY_INPUT_VA,
        ENTRY_HANDDRAW_VA,
        ENTRY_GNAV_VA,
        ENTRY_WM_ONGOING_VA,
        ENTRY_WM_HOVER_VA,
    )
    if args.ndk_bin:
        print(f"=== Recompiling sf_hooks.c via {args.ndk_bin} ===")
        (
            cave_blob,
            precomp_va,
            mesh_va,
            collider_va,
            update_va,
            clap_va,
            input_va,
            handdraw_va,
            gnav_va,
            wm_ongoing_va,
            wm_hover_va,
        ) = compile_sf_hooks_from_source(args.ndk_bin)
        print(f"Compiled {len(cave_blob)} B (SHA256={hashlib.sha256(cave_blob).hexdigest()})")

    stock_so = args.stock_so
    serial = None
    if args.pull or not os.path.exists(stock_so):
        serial = detect_puck_serial(args.serial)
        print(f"=== Pulling stock libspaceflinger_jni_vulkan.so from Puck ({serial}) ===")
        stock_so = pull_stock_spaceflinger(serial, os.path.join(REPO_ROOT, "research_dump"))

    zip_path = build_module(
        stock_so,
        SCRIPT_DIR,
        cave_blob,
        precomp_va,
        mesh_va,
        collider_va,
        update_va,
        clap_va,
        input_va,
        handdraw_va,
        gnav_va,
        wm_ongoing_va,
        wm_hover_va,
    )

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
