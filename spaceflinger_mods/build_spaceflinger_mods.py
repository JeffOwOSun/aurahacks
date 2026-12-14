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
  xr-panel clap <on|triple|off> # Configure 3D clap toggle: on (strict 2-clap), triple (3-clap), off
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
ENTRY_INPUT_VA = 0x4D4A4E4
ENTRY_HANDDRAW_VA = 0x4D4A568
ENTRY_GNAV_VA = 0x4D4A580
ENTRY_WM_ONGOING_VA = 0x4D4A59C
ENTRY_WM_HOVER_VA = 0x4D4A5D8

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

# Precompiled freestanding ARM64 code blob from sf_hooks.c v2.3 (8334 bytes, zero .data/GOT relocs, BTI-clean).
# Verified SHA-256: 4169b3035117a3b3966a340d7ee53d4de650d96eaf122531335fbc57751d495e
SF_HOOKS_HEX = (
    "5f2403d5fe0f1ef8f44f01a9f403002a1f040071e0031faa2b040054f303012a"
    "3f040071cb0300549b0100947a010094e8ffffd000102e1e6202221e01014cbd"
    "08b0a8522020201e004c211e0110211e0020211e21cc201e8002221e2008201e"
    "2108221e0201271e0020221e20d4221e0d0100540201271e4318201e4218211e"
    "6020221e624c221e0008221e2108221e0800381e2900381e008109aaf44f41a9"
    "fe0742f8c0035fd65f2403d55f2403d5e20308aae30314aae403132a8e010014"
    "5f2403d55f2403d5fd7bbba9e00701a9e20f02a9e41703a9e61f04a9e00317aa"
    "e10302aa87020094e61f44a9e41743a9e20f42a9e00741a9fd7bc5a847dffd17"
    "5f2403d55f2403d5e10313aa2e0400145f2403d5ff4301d1fe0b00f9f85f02a9"
    "f65703a9f44f04a9f30301aaf40300aa59010094f50300aaf9040094e8fffff0"
    "088d4c39a8010035e8fffff008790c912900805203054039040140391f2003d5"
    "01f90050020000b042483b91800080520915003945aefd97f8fffff0530b00b4"
    "e8fffff008794c391f090071c30a005469024039890a003469124039490a0034"
    "69c24339090a00346202502d090000b026b94dbd0108201e4304021f618a40bd"
    "230c011f6020261e2d0a0054637241bd656e41bd6408231ea710051f647641bd"
    "871c041fe020261e2d090054e9fffff0291543b9bf02096b240b00540038231e"
    "4238251e090000b02138241e0308201e0820201e420c021f0340211e2108011f"
    "22d14dbd604c201e2020221e6d000054e9fffff0350903b9e9fffff029410c91"
    "2a3140392b0140b95f090071b6020b4be3000054df2e0a71a30000542020221e"
    "ebfffff07f750c39ead79f1a5f050071ac0700548a0c00345f050071c1120054"
    "0a0000b042b14dbd2020221e450c00540a0000b041c54dbd0020211e450d0054"
    "eafffff04a0943b9aa020a4b5fb10471a80c0054243d40392a0080521f2003d5"
    "01ee0050020000b042d8399180008052e303082a350100b92a350039ebadfd97"
    "57000014e8fffff009714c393f090071e3000054e9fffff0291143b9a902094b"
    "3f2d0a71430000541f390679730100b4087f4c3928010034689205917f020039"
    "7f1200397f3202397fc203397fe205397f3e00f91f0100f9e00314aae10313aa"
    "5ad4fd97f44f44a9fe0b40f9f65743a9f85f42a9ff430191c0035fd6e8fffff0"
    "eaffff175f090071a00500545f0d0071210b00540a0000b042894dbd2020221e"
    "6c0500540a0000b042b14dbd2020221e25050054cad202515f59077148050054"
    "eafffff04a0d43b9a7020a4bffb00471a80400540a0000b041c54dbd0020211e"
    "250400542a354039350100b94a050011431d00122a3500397f00086bc2030054"
    "1f2003d5e1e40050020000b0420c3c9180008052e403082ae503162aa3adfd97"
    "0f0000142020221e4d060054e8fffff01f750c392a0080522f000014080000b0"
    "00894dbd2020201ead000054e8fffff0150d03b96a008052270000144a008052"
    "25000014ea031f2ae8fffff01f750c3921000014097f4c3937010052177f0c39"
    "97000035e9fffff02a0080522a810c39a9421f11eafffff04a510c911f2003d5"
    "01e00050020000b042f8389180008052e403082ae503172ae603162a490100b9"
    "5f25003979adfd97082a8852ff020071e00300918869a872e9079f1a01028052"
    "e827002928008052f6230129fa050094ea031f2ae8fffff00a710c39b3f1ffb5"
    "96ffff175f2403d5fe4fbfa9f30300aab0dbfd976800009409040094e8fffff0"
    "097d4c39680640b9490100341f31007189008052080200542a0080524821c81a"
    "8a0282521f010a6ac10100540a000014e9fffff02a814c394a0100341f1d0071"
    "3f810c3929008052600000541f1100718100005428008052690600b968a60039"
    "fe4fc1a8c0035fd65f2403d5e8fffff0087d4c391f01007121009f1a2ffdfd17"
    "5f2403d5e8fffff0087d4c3968000034e0031f2ac0035fd6e8dffd175f2403d5"
    "5f2403d5e9230091fd7bbca9e00701a9e22302a9e91b00f900013fd6e01b40f9"
    "e11b40b9e21340f9230080523f040094fd7bc4a8c0035fd65f2403d55f2403d5"
    "e9430091fd7bbca9e00701a9e22302a9e91b00f900013fd6e01b40f9e11b40b9"
    "e21340f90300805230040094fd7bc4a8c0035fd65f2403d5fe4fbfa9e8fffff0"
    "f30300aa08a54c3968020036d30000b4e8fffff0089941f9680208cb1fc900f1"
    "63010054e8fffff0000000b000783c9121008052139901f96f040094e8ffffd0"
    "08054cb91f00086b21010054fe4fc1a8c0035fd6000000b000783c9121008052"
    "65040094e8fffff0139901f9fe4fc1a8810400145f2403d5ff8300d1e1030091"
    "20008052fffb00a9ff0300f9e92cfe97e803002ae0031faa88010035699b86d2"
    "e80740f90b7d8052c9f6baf249d0dbf26963e8f2087d499be90340f90afd5293"
    "48fd488b20210b9bfe0b40f9ff830091c0035fd65f2403d5ff8303d1e85300fd"
    "fe5700f9f85f0ba9f803042af70303aaf6570ca9f50301aaf44f0da9f30302aa"
    "f40300aadcffff97f60300aabaffff9708008012a006402dff23132908f8a752"
    "e1730291e87f122908f0a752e2630291e3530291e4430291e5330291e6230291"
    "e7e30191e00317aaff231129ff8300b9ff3f00f96d0000940840201e370600b4"
    "18060035e00240b9ba00009408a0403968000034000c40bd0200001400103e1e"
    "e48b40bde39f40b9090000b0161800f90238241e030400b9e83f40f90810012d"
    "e183522d080c00f9e88340b94340211e4820201e0004022d624c221e23ad4dbd"
    "e9ffffd029054cb908240429280080524020231e08a000394d020054080000b0"
    "02c14dbd0020221ecb010054e38b512d00c0221e21c0221e84c0221e05c1221e"
    "1f2003d5e1c20050020000b042443a9142c0221e63c0221e8000805293acfd97"
    "0821201ec902005400e4006fe8031faae92300912069a83c084100911fc101f1"
    "a1ffff54a01e40bda86640390820201e0d0200540802003428008052a00240fd"
    "890c8052e8730039e823009108710091e00700fde82300bd11000014e80313aa"
    "e00314aae10315aa5ecffd971800001448feff34e8e29652e9230091281aa772"
    "000d040ee84d82526850b772e81b00b92851009149008052e00700fd2a008052"
    "e93b00b9f52300910a010039e80313aae00314aae10315aa00102e1e01102e1e"
    "02102e1e220080524ccffd97f44f4da9fe5740f9f6574ca9e85340fdf85f4ba9"
    "ff830391c0035fd65f2403d5ff4302d1edb3016d0c40201e0000c03de0030091"
    "ee0b00fdebab026d2b40201ee9a3036dfe2700f9fa6705a9f90301aaf85f06a9"
    "f70303aaf80302aaf65707a9f50305aaf60304aaf44f08a9f30307aaf40306aa"
    "e003803db7000094fa03002ae0030091e0a0fd97e00300910840201e2940201e"
    "4a40201e4bacfd970140211e0820201e080000b0e0030091204c201e0190261e"
    "0020211e01994dbd08d4211e01102e1e2e4c201ecd092c1ecc092b1e55010094"
    "0b40201ea041201ee0031a2a8141201e6241201e8a010094590000b43a0300b9"
    "580000b40d0300bd570000b4ec0200bd560000b4cb0200bd550000b4ae0200bd"
    "540000b4800200bd730000b46826002d6a0a00bd01182e1e02e4002f0820201e"
    "f44f48a9fe2740f9f65747a9ee0b40fdf85f46a9fa6745a9e9a3436debab426d"
    "edb3416d20cc221eff430291c0035fd65f2403d5e9031faae8ffffd008213091"
    "0a01098b4aa140398a0000340a6969b85f01006b0003005429e100913f011cf1"
    "01ffff54e9031faaeaffffd04ac130914b8543388b010034290500913f8100f1"
    "81ffff54eafffff00c0780524b4544b9691140926b0500112c21ac9b4b4504b9"
    "9fa100390a07805228210a9b000100b9020000140801098be00308aac0035fd6"
    "5f2403d5c00900b4a10900b40820201e61090054200040fd080000b001e8a00e"
    "02f8a02e401ca12e02d4200e00f146fd01e4a22e00e4002f283c0c0e2900261e"
    "2801082ac8070037ffc300d1fe4f02a9f30300aae203803dcffeff97aefeff97"
    "6002c03de0430091e007803d3d00009400e4002f1f080031e0050054e503c03d"
    "f303002a1f040071cb030054090000b00a0000b0e8031faa209d4dbd41c94dbd"
    "e9ffffd0292130912a01088b4ba140392b0200344a0540b95f01136bc1010054"
    "2a01088b431140bd6020251e62cc251e4020201e0d0100546338251e4208211e"
    "6440211e6820201e834c231e6020221e8902005408e100911f011cf161fdff54"
    "e0430091cb000094e303c03d0240201ee003132a61040c5e6040201e00010094"
    "01102e1e02e4002f0820201e2118201e20cc221efe4f42a9ffc30091c0035fd6"
    "2801088b00102e1e02e4002f010d40bd0018211e2820201e00cc221ef6ffff17"
    "5f2403d5201600b4080440f9e81500b4ff8301d10000c03df85f03a957018052"
    "f65704a9150000b0b5b23e91f44f05a9f3031f2a140000b094a23791160000d0"
    "d6c60191180000b018e33c91fe1300f9e007803de90f40f9291100b428414139"
    "8800003708fd41d3294501910200001428a545a91f1d00f123100054091000b4"
    "2a0140395f0d0171e10100542b0080527f1d00f1200100542c696b388d6a6b38"
    "6b0500919f010d6b40ffff546b0900d17f1500f18900005420008012930d0034"
    "6d0000141f3100f1a30d00545fdd0171c10300542b0080527f3100f120010054"
    "2c696b38ad6a6b386b0500919f010d6b40ffff546b0900d17f2d00f163020054"
    "1f3100f1c00b00542c3140398ac100515f250071280a0054eb031f2a29350091"
    "083500d16b31171b6bc10051880900b42c154038080500d18dc10051bf250071"
    "29ffff54460000141f5500f1820400541f4100f1430900545fcd017101090054"
    "ec031faa2a050091eb030caa9f3d00f1e0000054cc020b8b4d696b388c054039"
    "bf010c6b6c05009100ffff541f4100f1600700547f3d00f1230700542c414039"
    "8ac100515f25007188050054eb031f2a29450091084500d16b31171b6bc10051"
    "e80400b42c154038080500d18dc10051bf25007129ffff54210000145fcd0171"
    "e10400542b0080527f5500f1200100542c696b380d6b6b386b0500919f010d6b"
    "40ffff546b0900d17f5100f123faff541f5500f1400300542c5540398ac10051"
    "5f250071a8010054eb031f2a29590091085900d16b31171b6bc10051080100b4"
    "2c154038080500d18dc10051bf25007129ffff5402000014eb031f2a7f010071"
    "42c94a7a60319f5a730000351f080031000200541f000071cc010054e0430091"
    "529afd97e00700a9210100b4e0030091549afd97c0000034e003c03d73060011"
    "7f1a0071e007803d61edff5400008012f44f45a9fe1340f9f65744a9f85f43a9"
    "ff830191c0035fd600008012c0035fd65f2403d5ff8301d1e923046d08102f1e"
    "eb2b036dfe4f05a9e00500b4080440f9f30300aa880500b4e00313aa6d9ffd97"
    "680640f9080500b4000140f9c00400b4080040f9880400b4083940f9480400b4"
    "0940201e2b40201e4a40201e00013fd6a00300b4e8430091c29bfd97e81340f9"
    "280300b40001c03de003803de80740f9a80200b4e0030091569ffd976139211e"
    "2039201e080000b04239221e2108211e0004001f019d4dbd4000021f0020211e"
    "24010054080000b000c0211e01bd4dbd0020211e204c201e0110231e0020211e"
    "28cc201e0041201efe4f45a9e923446deb2b436dff830191c0035fd65f2403d5"
    "03e4002f1f080031610000546040201ec0035fd60800009004c14dbd0020241e"
    "64ffff5408000090048d4dbd2020241ee4feff54e8ffffd01f040071043943bd"
    "ab030054e8ffffd0084143b91f0500712b030054e9ffffd0294543b93f01006b"
    "01010054e8ffffd0044943bd01102c1e8020211ec9fcff54e8031f2a19000014"
    "e9031faa0a0500d1ebffffd06b310d915f0109eb000100546c8540b829050091"
    "9f01006b61ffff5464c15fbc3f0108ebe3fdff5405102c1e8020251e89faff54"
    "e8ffffd0053d43bd28008052a820201e8d0000540118211e2020251e84f9ff54"
    "0900009003e4002f06102e1e21814dbd090000900710301e25a14dbd09000090"
    "0128211e2118251e2820201e614c211e2020261ec1cc211e0610211e1f010071"
    "3008211e2118071f060a211e21a54dbd09000090279d4dbd8408271ec504051f"
    "c51c251ea408241e8020271e04f6ff540800009003bd4dbd0800009005914dbd"
    "8841a8524020231e0018251e624c221e0310231e4020231e62cc221e4218241e"
    "0020211e204c201e0101271e4020201e004c221e02e4002f0020211e43cc201e"
    "9bffff175f2403d5ff0302d1ec1300fdeb2b036de923046dfe5f05a9f65706a9"
    "f44f07a9e00300b4f40301aa4dccfd97f30300aa940300b4730300b426fdff97"
    "f60300aa04fdff970800009088b641bd00954dbd0021201e6402005408000090"
    "89ba41bd00a94dbd2021201ec4010054800240b90ffeff9708a04039f50300aa"
    "48020034e9ffffb0aa2640b929054cb95f01096bf7079f1ad60100b513000014"
    "f3031faae00313aaf44f47a9f65746a9ec1340fdfe5f45a9e923446deb2b436d"
    "ff030291c0035fd637008052f60000b4a91a40f9c90209cb3fdd01f1e9969f1a"
    "3f05007101feff541f010071e8169f1a680800360041201e2141201e08008012"
    "ff23052908f8a752e1b30091e87f012908f0a752e2a30091e3330091e4230091"
    "e5130091e6030091e7430091e00314aaff230029ff1b00b9ff0b00f98bfdff97"
    "a8a24039280d0034a10a40bd2820201ee8d79f1a0820201ee9d79f1a2801084a"
    "080100524d0200542820201e0d0200540238211e0020211e0800009009000090"
    "00cc211e4340211e4820201e624c221e23cd4dbdff0200714018201e02854dbd"
    "621c221e0020221ee8c79f1ae92f40b9e02b40bde20f40bdb61a00f9a90600b9"
    "e9ffffb0ea0b40f929054cb9eb1b40b9a00a022daa0e00f9ab260429a8080034"
    "e00740bd02e4002f2820201e2008201e00cc221ea00e00bdabffff178002c03d"
    "e0430091e007803d529efd97e04300910b40201e2c40201e4a40201ebda9fd97"
    "0140211e0820201e08000090a746432da52240bd204c201e0190261e0020211e"
    "01994dbd08000090039d4dbd08d4211e01102e1e204c201eb006422d0409201e"
    "2009201e8020301e86cc301e0020211e02cc211ec020231e4d0100548438301e"
    "0800009012854dbdc608321e9040211e8820201e044e241e8020261eccf2ff54"
    "8439311e6639271e4539251e4020231e8408241ec410061fa410051f0d020054"
    "0038211e0800009003854dbd0140211e0820201e204c201e4108231e0020211e"
    "e8d79f1a070000140820201e8d010054e00314aad944f0976bffff17e8031f2a"
    "0900009020b54dbd8020201e4cefff5428ef0737b61a00f963ffff17e82f40b9"
    "bf0600f9e02b40bde10f40bdb61a00f9a80600b9e80b40f9e91b40b9a006022d"
    "a80e00f9e8ffffb008054cb9a922042928008052a8a2003953ffff175f2403d5"
    "e8ffffd009854c39e8ffffd0a9000034091943b90900094b3fe90371430c0054"
    "ff8303d1001903b90000009000e43e91e1030091fe6300f9f44f0da931a2fd97"
    "1f040071f3031f2aeb010054e8034039f403132aa80100341fc5007133008052"
    "c00000541f510171800000541fd1017140000054f3031f2ae90740393401084a"
    "02000014f403132a0000009000c03791e18301911ba2fd971f04007148008052"
    "4b020054e98341390902003428c100511fd90071280100542a0080524821c89a"
    "ea030ab22a0080f21f010aea60000054e8031f2a0500001428191f121fc90071"
    "480080520815881ae9ffffd029790c912a0d4039280100394a040034e9ffffd0"
    "29894c399f02096b80040054e9ffffd0297d0c91340d0039d300003529014039"
    "89000034e9ffffd02a0080522a810c39e9ffffd01f2003d541510050020000b0"
    "421c0091041d001280008052e303132a337d0c3905a9fd9709000090082a8852"
    "e083019120ed46fd8869a87201028052e84f0c29e03700fd8701009407000014"
    "e8ffffd0087d0c9129008052140d00390909003913010039f44f4da9fe6340f9"
    "ff830391c0035fd65f2403d5200a00b4ff8301d1f44f05a9f40302aafe5f03a9"
    "f65704a9e20800b4f503032af60300aaf303012ae8fbff97e8ffffd0f7ffffd0"
    "000100b4092942f9c90000b4090009cb3fe903f162000054e02643b909000014"
    "1f0400f1e1031f2a09849f9a0000009000303891092902f937000094e02603b9"
    "1f040071eb050054e00316aa45fdff97e82643b91f00086b4105005488624039"
    "800a40fd2a488a5289124039811240fde303002a1f010071021ca04e850240b9"
    "eb079f1a3f010071860a40b9e8079f1abf020071aa2aa872e9079f1a2204186e"
    "ea0301290909092ae8ffffd0f317022927050b2a09a14c39e203823ce61f0329"
    "a901003701040c5e00c0221e290080521f2003d5614500500200009042383d91"
    "80008052e403132a09a10c3921c0221ea6a8fd97e0230091010580522e010094"
    "f44f45a9f65744a9fe5f43a9ff830191c0035fd65f2403d5ffc301d1fe4f06a9"
    "f303012ae10300917ea1fd971f040071ab020054e803403968020034e8034039"
    "09c100513f250071e8010054ea03002ae9030091f3031f2a290140b24a0500d1"
    "4b01805268220b1b13c10051ca0000b4281540384a0500d10cc100519f250071"
    "29ffff54e003132afe4f46a9ffc30191c0035fd65f2403d5ffc303d10010201e"
    "f44f0ea9f303002a0000009000503f91ea6300fde9a30c6dfe6f00f94a000094"
    "01102e1e4855a85200000090009038910020211e204c201e0110211e0020211e"
    "28cc201e0001271e3f0000940ae4002f0820201ec862a8520101271e000000b0"
    "005c0191404d201e0020211e29cc201e00102f1e340000940820201e0190221e"
    "e8ffffb0e9ffffd008010cbde8ffffd0f4ffffd000000090004c3e91404d201e"
    "e1830191293903bd9f4203b90020211e2acc201e0a3d03bd32a1fd971f040071"
    "6b000054e0830191320000940000009000b43f91e10300912aa1fd971f040071"
    "6b000054e00300912a00009420c1221e41c1221ee8ffffb002c1221e844243b9"
    "13050cb9e8ffffd0290080521f2003d581360050020000b042ac009180008052"
    "e303132a09a50c3930a8fd97f44f4ea9fe6f40f9e9a34c6dea6340fdffc30391"
    "c0035fd65f2403d5ffc301d1e1030091e83300fd0840201efe3700f909a1fd97"
    "1f040071cb000054e803403988000034e00300916bfcfd970840621e0041201e"
    "fe3740f9e83340fdffc30191c0035fd65f2403d5e01300b408004039a8130034"
    "e8ffffd0094143b93f7d00712c130054f44fbfa900e4002f2d0080d20190241e"
    "0f0000900d00c2f2e1031faae2a94dbd0a0400912b00c0d22c0080520d00e1f2"
    "4e018052efffffd0ef210d91d062a852f1ffffd031120d91227c4093217c60d3"
    "4404001145080011e30302aa06686338dfac0071cd000054dfb00071c0000054"
    "dfec0071800000540a000014df800071e10000546304009121000b8b42040011"
    "84040011a5040011f1ffff17060e003421fc609307686138f3e800517f2a0031"
    "e3040054e1031f2a211c0e1b47696338e603042af403052a6304009142040011"
    "e4c00051a504001121c000519f280071c4040011a3feff547f2a003103030054"
    "ffe8007160000054fff40071810200544304001103e4002f04c8633885c00051"
    "bf240071e802005442c1348b83c00051441440386400221ec604001183c00051"
    "7f2800716310011f23ffff54c304001125008052e203062a0b000014617c4093"
    "026861388321c29a5fec007162000d8a449840fa4107005421040091f9ffff17"
    "e5031f2a9fb8007161020054427c4093430800910268633844c000519f240071"
    "a80100544440201e4401038b42c00051630400114500221e8214403845c00051"
    "bf280071a30c041f8408221e03ffff5425008052250300343f040071eb020054"
    "6820201e0402271e034c231e6020241e83cc231e3f0500712b010054e203092a"
    "e4030faa85c05fb8bf00016b40010054420400f18420009161ffff5422ce298b"
    "29050011094103b9410000b9430400bd02000014830000bd617c409302686138"
    "8321c29a5fec007162000d8a449840fa6100005421040091f9ffff1702c86138"
    "620000343f8100718befff54f44fc1a8c0035fd65f2403d5ff0301d1f65702a9"
    "f6ffffd0c84a44b9f44f03a9f403012af30300aafe0b00f91f010071ad010054"
    "15050051f403142ae003152ae10313aae20314aad32ffe974003f8b6e003152a"
    "e10313aae20314aace2ffe97150000144100815240008052e2031f2a0101a072"
    "1630fe97e001f83700e4006f480080d2e1030091a8c9aff202028052f503002a"
    "e80fc0f20820e0f2e80300f9e00700fd0430fe9700010034e003152a3db5fd97"
    "f44f43a9fe0b40f9f65742a9ff030191c0035fd6a8060011c84a04b9daffff17"
    "cdccccbecdcccc3c48e1fa3c295c0f3ee4cb1640cdcc4c3ecdcc4c3d0ad7233c"
    "6666263f3333b33ecdcccc3d8fc2f53c4b5cc73b0ad7233bbd3786356666e63e"
    "cdcccc3e295c8f3dae47613e0ad7a33b0ad7233d000000000000000002000000"
    "cdcccc3e295c0f3e43617074696f6e0064656275672e617572616861636b732e"
    "636c61705f746f67676c650064656275672e617572616861636b732e776d5f74"
    "61736b0064656275672e617572616861636b732e63757276655f73747200436c"
    "617020746f67676c65202825642f256429202d3e2068616e645f6d757465643d"
    "25642064743d25756d7320636c6f73653d25756d7300436c617020312f256420"
    "61726d656420286d757465643d256429006d657368207461736b3d256420573d"
    "252e32666d20483d252e32666d20443d252e32666d20533d252e3266202d3e20"
    "52773d252e32666d20526c3d252e32666d0041585249462068616e647320686f"
    "6f6b2061637469766520286d757465643d2564206e6565645f636c6170733d25"
    "642900436c61702025642f25642061726d6564202864743d25756d7329006465"
    "6275672e617572616861636b732e70616e656c5f7665720073706163652d7472"
    "616e73666f726d2d7461736b2d00776d5f686964206669727374206869743a20"
    "7461736b3d2564206465763d2575207074723d25642070783d28252e31662c25"
    "2e3166292062746e3d257520666c673d25750064656275672e61757261686163"
    "6b732e63757276655f6f760077696e646f772d7461736b2d0064656275672e61"
    "7572616861636b732e68616e645f6d757465640064656275672e617572616861"
    "636b732e70616e656c5f73730064656275672e617572616861636b732e637572"
    "76655f6f76320068616e642070726f70202d3e206d757465643d2564206e6565"
    "645f636c6170733d256400636667207625753a207374723d252e306625252061"
    "73703d252e32662073733d252e326678206f763d25640064656275672e617572"
    "616861636b732e63757276655f6173700073706163652d726f6f742d7461736b"
    "2d00417572614861636b73534600"
)
SF_HOOKS_BLOB = bytes.fromhex(SF_HOOKS_HEX)
assert len(SF_HOOKS_BLOB) == 8334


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
        "name=XREAL Aura SpaceFlinger 4K, Adaptive Curved Panels, Strict Clap Toggle & WiredMirror HID\n"
        "version=v2.3.0\n"
        "versionCode=230\n"
        "author=AuraHacks\n"
        "description=Adaptive distance/width cylindrical curved panels (0%-150% wrap strength), "
        "per-window independent overrides (Auto/Flat/Custom) with live hot-reload, exact curved "
        "raycast hit-testing, 2x-4K panel supersampling, strict 3D two-hand double/triple-clap "
        "hand-tracking mute/unmute with XR HUD toast, and WiredMirror USB HID forwarding.\n"
    )

    customize_sh = """#!/system/bin/sh
ui_print "********************************************************"
ui_print " XREAL Aura SpaceFlinger Mods v2.3 (Zero-Brick)"
ui_print " Adaptive Curve + 4K SS + Strict 3D Clap + WiredMirror HID"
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
  echo "=== AuraHacks SpaceFlinger Panel Mods v2.3 ==="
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
    2*|3*) CT_STR="TRIPLE (ultra-strict 3-clap)" ;;
    *) CT_STR="ON (strict 3D double-clap)" ;;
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
      on|double|1) setprop debug.aurahacks.clap_toggle 1 ;;
      triple|3|2) setprop debug.aurahacks.clap_toggle 2 ;;
      off|0) setprop debug.aurahacks.clap_toggle 0 ;;
      *) echo "Usage: xr-panel clap <on | triple | off>"; exit 1 ;;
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
    echo "Usage: xr-panel <status | strength <0..150|off> | aspect <uw|16:10|all|ratio> | supersample <1.0..3.0|off> | override <pkg|tid> <auto|flat|0..150> | tasks | sync-tasks | hand <on|off> | clap <on|triple|off> | restore-stock>"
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
