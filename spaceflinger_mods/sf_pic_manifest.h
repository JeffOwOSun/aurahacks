/*
 * AuraHacks SpaceFlinger v4.0 Position-Independent Code (PIC) Binary ABI Manifest
 *
 * Shared contract between:
 *   - spaceflinger_mods/sf_core.h                 (shared freestanding types, header, trampolines)
 *   - spaceflinger_mods/sf_plugin_curved.c        (Feature 3: aura-curved-panels + Follow Mode + Tiling/Pill-Drag + Near-Field Direct Poke, Hooks 1-4, 13-17, 19-20)
 *   - spaceflinger_mods/sf_plugin_input.c         (Feature 4: aura-spatial-mouse + VKB/Swype + Pill-Drag, Hooks 5-12, 18)
 *   - spaceflinger_mods/sf_hooks.c                (unified PIC translation unit)
 *   - spaceflinger_mods/build_spaceflinger_mods.py (NDK PIC compiler & header stamper)
 *   - patcher/sf_patcher.c                        (on-device pure-C ELF64 ARM64 relocator)
 *
 * Layout of sf_hooks_pic.bin (mapped into appended RX PT_LOAD at any 4KB-aligned cave_va,
 * with zero-initialized RW .bss at bss_va = cave_va - hdr.bss_delta):
 *
 *   [0x0000 .. 0x007F]  128-byte SfPicHeader (.text.pic_header)
 *   [0x0080 .. 0x0167]  58 x 4-byte ARM64 trampoline stubs (.text.plt_tramp)
 *                       (each slot initialized to `udf #0` == 0x00000000;
 *                        overwritten at patch time with `b <resolved_target_va>`)
 *   [0x0168 .. blob_sz] All 20 hook entries (.text.entry_*) + helpers (.text) + .rodata
 *
 * Position-Independence Invariant:
 *   - Linked at dummy 4KB-aligned base V_CAVE = 0x100000, V_BSS = V_CAVE - SF_PIC_BSS_DELTA.
 *   - Zero .data, zero .got, zero R_AARCH64_ABS64 relocations; only PC-relative ADRP+LO12
 *     and B/BL relocations. Linking at any two 4KB-aligned bases with the same bss_delta
 *     produces a bit-for-bit identical sf_hooks_pic.bin.
 */

#ifndef SF_PIC_MANIFEST_H
#define SF_PIC_MANIFEST_H

#include <stdint.h>

#define SF_PIC_MAGIC           0x34504653u /* "SFP4" in little-endian bytes */
#define SF_PIC_VERSION         4u
#define SF_PIC_BSS_DELTA       0x4000u     /* 16 KB: cave_va - bss_va (both 4KB-aligned) */
#define SF_PIC_CAVE_ALLOC_SIZE 0xC000u     /* 48 KB RX PT_LOAD allocation */
#define SF_PIC_HEADER_SIZE     0x80u       /* 128 bytes */
#define SF_PIC_TRAMP_OFFSET    0x80u       /* byte offset of .text.plt_tramp from cave_va */
#define SF_PIC_NUM_TRAMPS      58u         /* 55 .plt stubs + 3 local .dynsym helpers */
#define SF_PIC_NUM_ENTRIES     20u         /* All 20 hook sites */
#define SF_PIC_LINK_V_CAVE     0x100000u   /* Dummy 4KB-aligned link base VA */
#define SF_PIC_LINK_V_BSS      (SF_PIC_LINK_V_CAVE - SF_PIC_BSS_DELTA)

/*
 * Feature-plugin bitmask for independent SpaceFlinger patching (`--enable curved|input|curved,input`)
 * and automatic single-plugin fail-closed fallback on partial OTA ABI drift.
 */
enum SfPluginMask {
    SF_PLUGIN_CURVED = 1u, /* Hooks 1-4, 13-17, 19-20 (aura-curved-panels + Follow Mode + Near-Field) */
    SF_PLUGIN_INPUT  = 2u, /* Hooks 5-12, 18       (aura-spatial-mouse + VKB/Swype) */
    SF_PLUGIN_ALL    = 3u
};

typedef struct {
    uint32_t magic;            /* 0x34504653 ("SFP4") */
    uint32_t version;          /* 4 */
    uint32_t bss_delta;        /* 0x4000 (16 KB: cave_va - bss_va) */
    uint32_t cave_alloc_size;  /* 0xC000 (48 KB RX PT_LOAD) */
    uint32_t tramp_offset;     /* 0x80 (byte offset of .text.plt_tramp from cave_va) */
    uint32_t num_tramps;       /* 58 (55 PLTs + 3 local .dynsym helpers) */
    uint32_t num_entries;      /* 20 */
    uint32_t blob_size;        /* actual byte size of sf_hooks_pic.bin */
    uint32_t entry_offsets[SF_PIC_NUM_ENTRIES]; /* byte offset of each of the 20 hook entries from cave_va */
    uint32_t reserved[4];      /* pad to 128 bytes */
} SfPicHeader;

_Static_assert(sizeof(SfPicHeader) == SF_PIC_HEADER_SIZE, "SfPicHeader must be 128 bytes");

/*
 * Canonical ordered X-macro table of all 58 external call trampolines.
 * Fields: (ENUM_ID, C_STUB_SYM, ELF_SYMBOL_NAME, IS_DYNSYM_LOCAL, PLUGIN_MASK)
 *   IS_DYNSYM_LOCAL == 0: resolve via .plt stub (ADRP+LDR GOT -> .rela.plt -> .dynsym)
 *   IS_DYNSYM_LOCAL == 1: resolve directly as defined symbol VA in .dynsym
 *   PLUGIN_MASK: bitmask of SfPluginMask indicating which plugin(s) call this trampoline.
 *
 * CRITICAL: Both .text.plt_tramp in sf_core.h and SF_TRAMP_SYMBOLS[58] / SF_TRAMP_PLUGINS[58]
 * below are generated from this single list so indices and plugin masks can never drift.
 */
#define SF_PIC_TRAMP_LIST(X) \
    X(SF_TRAMP_PROPERTY_GET, plt_property_get, "__system_property_get", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_ATOF, plt_atof, "atof", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_ATAN2F, plt_atan2f, "atan2f", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_ASINF, plt_asinf, "asinf", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_SINF, plt_sinf, "sinf", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_COSF, plt_cosf, "cosf", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_CREATE_SPLIT_PANEL_MESH, plt_create_split_panel_mesh, "_ZN12spaceflinger20CreateSplitPanelMeshERN3imp11MeshFactoryERKNS_20SplitPanelMeshConfigE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_CREATE_PANEL, plt_create_panel, "_ZN3imp11MeshFactory11CreatePanelENS_18CreateQuadSettingsEN8filament4math7details5TVec3IfEENS0_19MeshDataStorageModeE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_HAS_RAY_INPUT_INTERSECTION, plt_has_ray_input_intersection, "_ZN7android23hasRayInputIntersectionERKNS_4LineERKNS_7details6TMat44IfEERKNS3_5TVec3IfEEfbPfSC_PS9_SD_", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_GET_PARENT, plt_node_get_parent, "_ZNK3imp4Node9GetParentEv", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_NODE_IS_VALID, plt_node_is_valid, "_ZNK3imp10NodeHandle7IsValidEv", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_NODE_GET_WORLD_POS, plt_node_get_world_pos, "_ZNK3imp4Node16GetWorldPositionEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_GET_WORLD_ROT, plt_node_get_world_rot, "_ZNK3imp4Node16GetWorldRotationEv", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_NODE_GET_WORLD_SCALE, plt_node_get_world_scale, "_ZNK3imp4Node13GetWorldScaleEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_CAMERA_MGR_GET_CAMERA, plt_camera_mgr_get_camera, "_ZNK3imp13CameraManager9GetCameraEv", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_MESH_GET_PRIM_COUNT, plt_mesh_get_prim_count, "_ZNK3imp12MeshRenderer17GetPrimitiveCountEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_CLOCK_GETTIME, plt_clock_gettime, "clock_gettime", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_LOG_PRINT, plt_log_print, "__android_log_print", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_FN_PANEL_UPDATE_MESH_ALL, fn_panel_update_mesh_all, "_ZN12spaceflinger13PanelRenderer10UpdateMeshEv", 1, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_HANDLE_INPUT_MODE_CHANGES, plt_handle_input_mode_changes, "_ZN12spaceflinger22InputTransitionManager22HandleInputModeChangesEv", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_HAND_SET_DRAW_MODE, plt_hand_set_draw_mode, "_ZN2ix6moohan5sysui12HandRenderer11SetDrawModeENS1_17HandRendererState8DrawModeE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_IS_GNAV_DISPLAYED, plt_is_gnav_displayed, "_ZN12spaceflinger22GestureNavigationInput18getIsGnavDisplayedERKN2ix6moohan5sysui26IOpenXrHandTrackingActions11HandActionsE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_AXRIF_UPDATE_HANDS, plt_axrif_update_hands, "Axrif_UpdateHandsSourceState", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_AXRIF_UPDATE_MOUSE, plt_axrif_update_mouse, "Axrif_UpdateMouseSourceState", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_SOCKET, plt_socket, "socket", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_CONNECT, plt_connect, "connect", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_WRITE, plt_write, "write", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_CLOSE, plt_close, "close", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_MOUSE_UPDATE_POS_SCALE, plt_mouse_update_pos_scale, "_ZN2ix6moohan5sysui13MousePlatform22UpdatePositionAndScaleERKNS1_12InputActions12RaycastStateE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_DRAWSPACE_CTOR, plt_drawspace_ctor, "_ZN3imp10debug_draw9DrawSpaceC2EN5utils6EntityEjNS0_11VertexSpaceE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_DRAWSPACE_LINE, plt_drawspace_line, "_ZN3imp10debug_draw9DrawSpace4LineERKN8filament4math7details5TVec3IfEES8_RKNS4_5TVec4IhEE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_DRAWSPACE_DTOR, plt_drawspace_dtor, "_ZN3imp10debug_draw9DrawSpaceD2Ev", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_FRAMETIME_GET_DELTA_SECONDS, plt_frametime_get_delta_seconds, "_ZNK3imp9FrameTime15GetDeltaSecondsEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_HIGHLIGHT_SET_CURVATURE_RADIUS, plt_highlight_set_curvature_radius, "_ZN2ix6moohan5sysui15HighlightVisual24SetCurvatureRadiusMetersEf", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_HIGHLIGHT_SET_HIGHLIGHT_STATE, plt_highlight_set_highlight_state, "_ZN2ix6moohan5sysui15HighlightVisual17SetHighlightStateENS1_20HighlightVisualState11RenderStateE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_LOCAL_FROM_WORLD_POINT, plt_node_local_from_world_point, "_ZNK3imp4Node19LocalFromWorldPointERKN8filament4math7details5TVec3IfEE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_GET_LOCAL_POS, plt_node_get_local_pos, "_ZNK3imp4Node16GetLocalPositionEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_ADD_CURVED_QUAD_COLLIDER, plt_node_add_curved_quad_collider, "_ZN3imp4Node12AddComponentIN2ix6moohan5sysui18CurvedQuadColliderEJRKN8filament4math7details5TVec2IfEERfEEENSt3__111conditionalIX13kIsSetupAsyncIT_DpT0_EENS_6FutureINS_15ComponentHandleISG_EEEENSF_IX24kIsSetupReturnTypeStatusISG_SI_EEN4absl12lts_202508148StatusOrISL_EESL_E4typeEE4typeEDpOSH_", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_GET_BOX_COLLIDER_POOL, plt_get_box_collider_pool, "_ZN3imp16ComponentManager16GetComponentPoolINS_11BoxColliderEEERNS_13ComponentPoolIT_EEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_GET_CQC_POOL, plt_get_cqc_pool, "_ZN3imp16ComponentManager16GetComponentPoolIN2ix6moohan5sysui18CurvedQuadColliderEEERNS_13ComponentPoolIT_EEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_POOL_ADD, plt_pool_add, "_ZN3imp17BaseComponentPool3AddENS_10NodeHandleE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_POOL_REMOVE, plt_pool_remove, "_ZN3imp17BaseComponentPool6RemoveEN5utils6EntityE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_SETUP_BOX_COLLIDER, plt_setup_box_collider, "_ZN3imp16ComponentManager22SetupComponentAfterAddILNS0_9SetupModeE1ENS_11BoxColliderEJRN8filament3BoxEEEEDaNS_15ComponentHandleIT0_EEDpOT1_", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_REGISTRY_GET_HAND_TRACKING, plt_registry_get_hand_tracking, "_ZN3imp8Registry3GetIN2ix6moohan5sysui26IOpenXrHandTrackingActionsEEEN4absl12lts_202508148StatusOrINSt3__117reference_wrapperIT_EEEEv", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_STATUS_UNREF, plt_status_unref, "_ZNK4absl12lts_2025081415status_internal9StatusRep5UnrefEv", 0, SF_PLUGIN_ALL) \
    X(SF_TRAMP_VKB_APPLY_USER_OFFSET, plt_vkb_apply_user_offset, "_ZN2ix6moohan5sysui15VkbLayoutHelper22ApplyUserOffsetIfValidERN3imp9TransformIfffEERKS5_RKNS3_15ComponentHandleINS1_18NodeDistanceScalerEEE", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_REGISTRY_GET_NODE_REGISTRY, plt_registry_get_node_registry, "_ZN3imp8Registry3GetIN12spaceflinger12NodeRegistryEEEN4absl12lts_202508148StatusOrINSt3__117reference_wrapperIT_EEEEv", 0, SF_PLUGIN_INPUT) \
    X(SF_TRAMP_REFORM_WALL_PINNING, plt_reform_wall_pinning, "_ZN12spaceflinger13ReformHandler34MaybeUpdatePositionFromWallPinningERKN3imp9FrameTimeE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_REFORM_SET_OPTIONS, plt_reform_set_options, "_ZN12spaceflinger13ReformHandler10SetOptionsERKN7android3gui11NodeUpdates13ReformOptionsE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_REGISTRY_GET_FOLLOW_GLOBALS, plt_registry_get_follow_globals, "_ZN3imp8Registry3GetIN2ix6moohan5sysui10FollowMode7GlobalsEEEN4absl12lts_202508148StatusOrINSt3__117reference_wrapperIT_EEEEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_FN_FOLLOW_CREATE_GLOBALS, fn_follow_create_globals, "_ZN2ix6moohan5sysui10FollowMode13CreateGlobalsERN3imp4ViewE", 1, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_GET_FOLLOW_MODE_POOL, plt_get_follow_mode_pool, "_ZN3imp16ComponentManager16GetComponentPoolIN2ix6moohan5sysui10FollowModeEEERNS_13ComponentPoolIT_EEv", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_FOLLOW_MODE_SETUP, plt_follow_mode_setup, "_ZN2ix6moohan5sysui10FollowMode5SetupEPKNS2_7GlobalsE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_POOL_POST_SETUP, plt_pool_post_setup, "_ZN3imp17BaseComponentPool9PostSetupERNS_9ComponentEb", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_FN_REFORM_PROPOSE_LOCAL_TRS, fn_reform_propose_local_trs, "_ZN12spaceflinger13ReformHandler28ProposeCpmNodeLocalTransformERKN8filament4math7details6TMat44IfEE", 1, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_REFORM_SET_POSE, plt_reform_set_pose, "_ZN12spaceflinger13ReformHandler7SetPoseERKN3imp9TransformIfffEE", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_COMPUTE_RAY_DEPTH, plt_compute_ray_depth, "_ZNK2ix6moohan5sysui19FreeformPositioning39ComputeRayDepthTranslationMetersInSceneERKN3imp10GenericRayIfEES7_RKN8filament4math7details6TMat44IfEESE_", 0, SF_PLUGIN_CURVED) \
    X(SF_TRAMP_NODE_SET_ENABLED, plt_node_set_enabled, "_ZN3imp4Node10SetEnabledEb", 0, SF_PLUGIN_INPUT)

/*
 * Canonical ordered X-macro table of all 20 SpaceFlinger hook sites.
 * Fields: (ENUM_ID, HOOK_ID_STR, ENTRY_C_SYM, PLUGIN_BIT)
 * Note: SF_HOOK_RC_STATE (15) and SF_HOOK_RC_CURSOR (16) share entry
 *       `aurahacks_rc_unwrap_local_point_hook`.
 */
#define SF_PIC_HOOK_LIST(X) \
    X(SF_HOOK_PRECOMP,       "HOOK_PRECOMP",       aurahacks_calc_precomp_size,          SF_PLUGIN_CURVED) \
    X(SF_HOOK_MESH,          "HOOK_MESH",          aurahacks_panel_update_mesh,          SF_PLUGIN_CURVED) \
    X(SF_HOOK_COLLIDER,      "HOOK_COLLIDER",      aurahacks_ray_intersect,              SF_PLUGIN_CURVED) \
    X(SF_HOOK_UPDATE,        "HOOK_UPDATE",        aurahacks_panel_update_hook,          SF_PLUGIN_CURVED) \
    X(SF_HOOK_CLAP,          "HOOK_CLAP",          aurahacks_axrif_update_hands,         SF_PLUGIN_INPUT) \
    X(SF_HOOK_INPUT,         "HOOK_INPUT",         aurahacks_handle_input_mode,          SF_PLUGIN_INPUT) \
    X(SF_HOOK_HANDDRAW,      "HOOK_HANDDRAW",      aurahacks_hand_set_draw_mode,         SF_PLUGIN_INPUT) \
    X(SF_HOOK_GNAV,          "HOOK_GNAV",          aurahacks_is_gnav_displayed,          SF_PLUGIN_INPUT) \
    X(SF_HOOK_WM_ONGOING,    "HOOK_WM_ONGOING",    aurahacks_wm_input_ongoing,           SF_PLUGIN_INPUT) \
    X(SF_HOOK_WM_HOVER,      "HOOK_WM_HOVER",      aurahacks_wm_input_hover,             SF_PLUGIN_INPUT) \
    X(SF_HOOK_MOUSE,         "HOOK_MOUSE",         aurahacks_mouse_update_pointer,       SF_PLUGIN_INPUT) \
    X(SF_HOOK_LASER,         "HOOK_LASER",         aurahacks_mouse_render_laser,         SF_PLUGIN_INPUT) \
    X(SF_HOOK_HIGHLIGHT,     "HOOK_HIGHLIGHT",     aurahacks_highlight_update_hook,      SF_PLUGIN_CURVED) \
    X(SF_HOOK_RC_UPDATE,     "HOOK_RC_UPDATE",     aurahacks_rc_update_hook,             SF_PLUGIN_CURVED) \
    X(SF_HOOK_SET_OPTIONS,   "HOOK_SET_OPTIONS",   aurahacks_set_options_curve_hook,     SF_PLUGIN_CURVED) \
    X(SF_HOOK_RC_STATE,      "HOOK_RC_STATE",      aurahacks_rc_unwrap_local_point_hook, SF_PLUGIN_CURVED) \
    X(SF_HOOK_RC_CURSOR,     "HOOK_RC_CURSOR",     aurahacks_rc_unwrap_local_point_hook, SF_PLUGIN_CURVED) \
    X(SF_HOOK_VKB_LAYOUT,        "HOOK_VKB_LAYOUT",        aurahacks_vkb_apply_layout,           SF_PLUGIN_INPUT) \
    X(SF_HOOK_REFORM_UPDATE,     "HOOK_REFORM_UPDATE",     aurahacks_reform_update_hook,         SF_PLUGIN_CURVED) \
    X(SF_HOOK_FREEFORM_MIN_DIST, "HOOK_FREEFORM_MIN_DIST", aurahacks_freeform_compute_depth,     SF_PLUGIN_CURVED)

enum SfTrampId {
#define SF_TRAMP_ENUM_ITEM(id, c_sym, elf_sym, is_local, pmask) id,
    SF_PIC_TRAMP_LIST(SF_TRAMP_ENUM_ITEM)
#undef SF_TRAMP_ENUM_ITEM
    SF_TRAMP_COUNT
};

enum SfHookId {
#define SF_HOOK_ENUM_ITEM(id, name_str, entry_sym, pbit) id,
    SF_PIC_HOOK_LIST(SF_HOOK_ENUM_ITEM)
#undef SF_HOOK_ENUM_ITEM
    SF_HOOK_COUNT
};

_Static_assert(SF_TRAMP_COUNT == SF_PIC_NUM_TRAMPS, "SF_TRAMP_COUNT must equal 58");
_Static_assert(SF_HOOK_COUNT == SF_PIC_NUM_ENTRIES, "SF_HOOK_COUNT must equal 20");

/*
 * Metadata tables are omitted when SF_PIC_FREESTANDING is defined (sf_core.h / sf_hooks.c)
 * so the freestanding ARM64 payload never emits pointer arrays or R_AARCH64_ABS64 relocs.
 */
#ifndef SF_PIC_FREESTANDING

__attribute__((unused))
static const char *SF_TRAMP_SYMBOLS[SF_PIC_NUM_TRAMPS] = {
#define SF_TRAMP_SYM_ITEM(id, c_sym, elf_sym, is_local, pmask) elf_sym,
    SF_PIC_TRAMP_LIST(SF_TRAMP_SYM_ITEM)
#undef SF_TRAMP_SYM_ITEM
};

__attribute__((unused))
static const uint8_t SF_TRAMP_IS_LOCAL[SF_PIC_NUM_TRAMPS] = {
#define SF_TRAMP_LOCAL_ITEM(id, c_sym, elf_sym, is_local, pmask) (uint8_t)(is_local),
    SF_PIC_TRAMP_LIST(SF_TRAMP_LOCAL_ITEM)
#undef SF_TRAMP_LOCAL_ITEM
};

__attribute__((unused))
static const uint8_t SF_TRAMP_PLUGINS[SF_PIC_NUM_TRAMPS] = {
#define SF_TRAMP_PLUGIN_ITEM(id, c_sym, elf_sym, is_local, pmask) (uint8_t)(pmask),
    SF_PIC_TRAMP_LIST(SF_TRAMP_PLUGIN_ITEM)
#undef SF_TRAMP_PLUGIN_ITEM
};

__attribute__((unused))
static const char *SF_TRAMP_C_NAMES[SF_PIC_NUM_TRAMPS] = {
#define SF_TRAMP_CNAME_ITEM(id, c_sym, elf_sym, is_local, pmask) #c_sym,
    SF_PIC_TRAMP_LIST(SF_TRAMP_CNAME_ITEM)
#undef SF_TRAMP_CNAME_ITEM
};

__attribute__((unused))
static const char *SF_HOOK_IDS[SF_PIC_NUM_ENTRIES] = {
#define SF_HOOK_ID_ITEM(id, name_str, entry_sym, pbit) name_str,
    SF_PIC_HOOK_LIST(SF_HOOK_ID_ITEM)
#undef SF_HOOK_ID_ITEM
};

__attribute__((unused))
static const uint8_t SF_HOOK_PLUGIN[SF_PIC_NUM_ENTRIES] = {
#define SF_HOOK_PLUGIN_ITEM(id, name_str, entry_sym, pbit) (uint8_t)(pbit),
    SF_PIC_HOOK_LIST(SF_HOOK_PLUGIN_ITEM)
#undef SF_HOOK_PLUGIN_ITEM
};

__attribute__((unused))
static const char *SF_HOOK_ENTRY_NAMES[SF_PIC_NUM_ENTRIES] = {
#define SF_HOOK_ENTRY_ITEM(id, name_str, entry_sym, pbit) #entry_sym,
    SF_PIC_HOOK_LIST(SF_HOOK_ENTRY_ITEM)
#undef SF_HOOK_ENTRY_ITEM
};

#endif /* !SF_PIC_FREESTANDING */

#endif /* SF_PIC_MANIFEST_H */
