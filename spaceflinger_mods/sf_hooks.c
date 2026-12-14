/*
 * AuraHacks SpaceFlinger Native Hooks (ARM64, freestanding code cave @ 0x4cd9a30)
 *
 * Linked directly at VA 0x4cd9a30 inside the unused RX page tail (0x4cd9a28..0x4cda000,
 * 1,496 zero bytes) of /system_ext/lib64/libspaceflinger_jni_vulkan.so (and libspaceflinger_jni.so).
 *
 * Runtime Android system properties (instant toggle via `setprop`, no reboot needed):
 *   persist.aurahacks.panel_supersample  (default "2.0"): 2D precomposition resolution multiplier
 *                                        (1.0 = stock, 2.0 = 2x up to 4096x4096, fixes blurry 2D UI & 3440x1440/4K!)
 *   persist.aurahacks.curve_radius       (default "1.8"): cylindrical curve radius in meters (0 = flat/off, 1.5 = 1500R, 1.8 = 1800R)
 *   persist.aurahacks.curve_min_aspect   (default "1.85"): minimum panel width/height aspect to auto-curve
 *                                        (1.85 curves 21:9 & 32:9 ultrawide only; 0 curves all wide Home Space panels)
 */

#include <stdint.h>

typedef struct {
    float x, y;
} vec2f;

typedef struct {
    float x, y, z;
} vec3f;

typedef struct {
    float w_m;
    float h_m;
    uint32_t pad0[4];
    uint8_t has_cutout_and_odd;
    uint8_t is_odd;
    uint16_t pad1;
    float corner_u;
    float corner_v;
} SplitPanelMeshConfig;

/* Exact imp::CreateQuadSettings layout verified from OpenXRSurfaceRenderer::UpdateMesh(int)
 * (0x4890c38..0x4890cf0) and imp::MeshFactory::CreatePanel (libImpress-jni-vulkan.so 0x14b124c). */
typedef struct {
    float size_x;          /* +0x00 */
    float size_y;          /* +0x04 */
    float center_x;        /* +0x08 */
    float center_y;        /* +0x0c */
    float z;               /* +0x10 */
    uint8_t flip_uv;       /* +0x14 */
    uint8_t pad15[3];      /* +0x15..0x17 */
    float radius;          /* +0x18 */
    uint8_t has_radius;    /* +0x1c */
    uint8_t pad1d[3];      /* +0x1d..0x1f */
    float corner_radius;   /* +0x20 */
    uint8_t has_corner;    /* +0x24 */
    uint8_t pad25[11];     /* +0x25..0x2f */
    uint32_t resolution;   /* +0x30 */
    uint8_t rest[0x3c];    /* +0x34..0x6f (total 0x70 bytes, all zero) */
} CreateQuadSettings;
_Static_assert(sizeof(CreateQuadSettings) == 0x70, "CreateQuadSettings must be 0x70 bytes");

/* External PLT symbols in libspaceflinger_jni[_vulkan].so (resolved via linker --defsym) */
extern int plt_property_get(const char *key, char *val);
extern double plt_atof(const char *s);
extern void plt_create_split_panel_mesh(void *factory, const SplitPanelMeshConfig *cfg);
extern void plt_create_panel(void *factory, const CreateQuadSettings *settings,
                             float sx, float sy, float sz, int storage_mode);
extern int plt_has_ray_input_intersection(const void *ray, const void *world_tr,
                                          const vec3f *scale, float curvature,
                                          int arg3, float *out_u, float *out_v,
                                          void *out_pos, void *out_norm);

static float read_prop_float(const char *key, float def_val) {
    char buf[96];
    int n = plt_property_get(key, buf);
    if (n <= 0 || buf[0] == '\0') {
        return def_val;
    }
    return (float)plt_atof(buf);
}

static float get_curve_radius(float w_m, float h_m) {
    if (w_m < 0.65f || h_m < 0.15f) {
        return 0.0f;
    }
    float radius = read_prop_float("persist.aurahacks.curve_radius", 1.8f);
    if (radius < 0.35f) {
        return 0.0f;
    }
    float min_aspect = read_prop_float("persist.aurahacks.curve_min_aspect", 1.85f);
    if (min_aspect > 0.0f && (w_m / h_m) < min_aspect) {
        return 0.0f;
    }
    /* Clamp radius >= w_m / 2.2 so arc angle never exceeds ~126 deg */
    float min_r = w_m * 0.46f;
    if (radius < min_r) {
        radius = min_r;
    }
    return radius;
}

/*
 * HOOK 1: PrecompositedPanelController::Update @ 0x486dd10
 * Computes supersampled precomposition output buffer size (clamped to 4096x4096).
 * Returns packed (uint64_t)out_w | ((uint64_t)out_h << 32).
 */
__attribute__((section(".text.entry_precomp"), used))
uint64_t aurahacks_calc_precomp_size(int w, int h) {
    if (w <= 0 || h <= 0) {
        return 0;
    }
    float mult = read_prop_float("persist.aurahacks.panel_supersample", 2.0f);
    if (mult < 1.0f) mult = 1.0f;
    if (mult > 3.0f) mult = 3.0f;

    float fw = (float)w * mult;
    float fh = (float)h * mult;
    if (fw > 4096.0f || fh > 4096.0f) {
        float sx = 4096.0f / fw;
        float sy = 4096.0f / fh;
        float s = (sx < sy) ? sx : sy;
        fw *= s;
        fh *= s;
    }
    uint32_t ow = (uint32_t)(int)fw;
    uint32_t oh = (uint32_t)(int)fh;
    return ((uint64_t)oh << 32) | (uint64_t)ow;
}

/*
 * HOOK 2: PanelRenderer::UpdateMesh(int) @ 0x495cc20 (replaces `bl CreateSplitPanelMesh@plt`)
 * Naked entry shim moves ARM64 indirect return register x8 into x2 so Clang saves it cleanly
 * in a callee-saved register across all helper calls.
 */
static void aurahacks_panel_update_mesh_impl(void *factory, const SplitPanelMeshConfig *cfg, void *saved_x8)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_mesh"), naked, used))
void aurahacks_panel_update_mesh(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x2, x8\n"
        "b aurahacks_panel_update_mesh_impl\n"
    );
}

static void aurahacks_panel_update_mesh_impl(void *factory, const SplitPanelMeshConfig *cfg, void *saved_x8) {
    float R = get_curve_radius(cfg->w_m, cfg->h_m);
    if (R <= 0.0f) {
        __asm__ volatile(
            "mov x8, %0\n"
            "mov x0, %1\n"
            "mov x1, %2\n"
            "bl plt_create_split_panel_mesh\n"
            :
            : "r"(saved_x8), "r"(factory), "r"(cfg)
            : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
              "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
              "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
        );
        return;
    }

    CreateQuadSettings qs;
    uint8_t *p = (uint8_t *)&qs;
    for (int i = 0; i < (int)sizeof(CreateQuadSettings); ++i) {
        p[i] = 0;
    }

    int draw_full = (cfg->corner_u > 0.0f) ? (cfg->is_odd != 0) : (cfg->is_odd == 0);
    if (draw_full) {
        qs.size_x = cfg->w_m;
        qs.size_y = cfg->h_m;
        qs.flip_uv = 1;
        qs.radius = R;
        qs.has_radius = 1;
        qs.resolution = 100;
    } else {
        qs.size_x = 0.0001f;
        qs.size_y = 0.0001f;
        qs.z = -0.001f;
        qs.flip_uv = 1;
        qs.resolution = 2;
    }

    __asm__ volatile(
        "mov x8, %0\n"
        "mov x0, %1\n"
        "mov x1, %2\n"
        "fmov s0, #1.0\n"
        "fmov s1, #1.0\n"
        "fmov s2, #1.0\n"
        "mov w2, #1\n"
        "bl plt_create_panel\n"
        :
        : "r"(saved_x8), "r"(factory), "r"(&qs)
        : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
          "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
          "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
    );
}

/*
 * HOOK 3: PanelCollider::HasIntersection @ 0x48eefe8 (replaces `bl hasRayInputIntersection@plt`)
 * Injects matching curvature = 1.0f / R into ray-cylinder hit-testing whenever curvature == 0.
 */
__attribute__((section(".text.entry_collider"), used))
int aurahacks_ray_intersect(const void *ray, const void *world_tr,
                            const vec3f *scale, float curvature, int arg3,
                            float *out_u, float *out_v,
                            void *out_pos, void *out_norm) {
    /* ARM64 AAPCS64 passes pointers/int in x0..x7 and float curvature in s0! */
    if (curvature == 0.0f && scale != 0) {
        float w_m = scale->x < 0.0f ? -scale->x : scale->x;
        float h_m = scale->y < 0.0f ? -scale->y : scale->y;
        float R = get_curve_radius(w_m, h_m);
        if (R > 0.0f) {
            curvature = 1.0f / R;
        }
    }
    return plt_has_ray_input_intersection(ray, world_tr, scale, curvature, arg3,
                                          out_u, out_v, out_pos, out_norm);
}
