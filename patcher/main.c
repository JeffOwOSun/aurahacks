/*
 * AuraHacks v4.0 Unified On-Device Patcher & OTA Guardian CLI (`aurahacks-patcher`)
 *
 * Subcommands:
 *   sf           Dynamic ELF64 ARM64 SpaceFlinger v4 PIC patcher + ABI verifier
 *                (--enable curved|input|curved,input with single-plugin fallback)
 *   dpin         DP-In Ultrawide (Preset C/A/B) pure-C patcher
 *   hz           60/72/90Hz SurfaceFlinger + policy pure-C patcher
 *   ota-status   Inspect active/inactive boot slots, KMI, KernelSU, & patch status
 *   ota-prepare  Preserve KernelSU + HID kernel into inactive OTA boot slot
 *   all          Run requested modules (--modules hz,dpin,curved,input) with
 *                fail-closed isolation and emit combined patch_status.json
 */

#include "patcher.h"

#include <stdbool.h>

static void print_usage(void) {
    fprintf(stderr,
            "aurahacks-patcher v%s — Zero-PC On-Device Self-Healing Patcher\n"
            "Usage: aurahacks-patcher <subcommand> [options]\n\n"
            "Subcommands:\n"
            "  sf           Patch libspaceflinger_jni_vulkan.so (--enable curved|input|curved,input)\n"
            "  dpin         Patch LT7911UXC FW, CamX sensormodule, chiusecaseselector, & overrides\n"
            "  hz           Patch surfaceflinger, libsurfaceflinger.so, & runtime_policy_config.json\n"
            "  ota-status   Inspect A/B slots, KMI compatibility, KernelSU, and patch status (JSON)\n"
            "  ota-prepare  Migrate active KernelSU kernel into staged inactive boot slot\n"
            "  all          Run --modules hz,dpin,curved,input independently and write patch_status.json\n"
            "  --version    Print version\n",
            AURAHACKS_PATCHER_VERSION);
}

static char *make_status_json(const char *status, const char *reason) {
    char esc[256];
    patcher_json_escape(reason ? reason : "", esc, sizeof(esc));
    char *fb = (char *)malloc(512u);
    if (!fb) return NULL;
    snprintf(fb, 512u, "{\"status\":\"%s\",\"reason\":\"%s\",\"stock_sha\":\"\",\"patched_sha\":\"\"}",
             status, esc);
    return fb;
}

static char *read_trimmed_json(const char *path, const char *fallback_status, const char *fallback_reason) {
    uint8_t *buf = NULL;
    size_t len = 0;
    if (path && read_entire_file(path, &buf, &len) == 0 && len > 0) {
        while (len > 0 && (buf[len - 1] == '\n' || buf[len - 1] == '\r' || buf[len - 1] == ' ')) {
            buf[--len] = '\0';
        }
        if (len >= 2 && buf[0] == '{' && buf[len - 1] == '}') {
            return (char *)buf;
        }
    }
    free(buf);
    return make_status_json(fallback_status, fallback_reason);
}

/*
 * Extracts a flat nested JSON object `,"<key>":{...}` from a single-line JSON string.
 * Returns a newly allocated `{...}` string or fallback JSON if absent.
 */
static char *extract_nested_obj(const char *json, const char *key,
                                const char *fallback_status, const char *fallback_reason) {
    if (json && key) {
        char needle[64];
        snprintf(needle, sizeof(needle), "\"%s\":{", key);
        const char *p = strstr(json, needle);
        if (p) {
            const char *start = p + strlen(needle) - 1u; /* points at '{' */
            int depth = 0;
            bool in_str = false;
            bool esc = false;
            for (const char *q = start; *q; q++) {
                char c = *q;
                if (in_str) {
                    if (esc) {
                        esc = false;
                    } else if (c == '\\') {
                        esc = true;
                    } else if (c == '"') {
                        in_str = false;
                    }
                } else {
                    if (c == '"') {
                        in_str = true;
                    } else if (c == '{') {
                        depth++;
                    } else if (c == '}') {
                        depth--;
                        if (depth == 0) {
                            size_t olen = (size_t)(q - start) + 1u;
                            char *out = (char *)malloc(olen + 1u);
                            if (!out) return NULL;
                            memcpy(out, start, olen);
                            out[olen] = '\0';
                            return out;
                        }
                    }
                }
            }
        }
    }
    return make_status_json(fallback_status, fallback_reason);
}

static bool parse_modules_csv(const char *arg,
                              bool *en_hz, bool *en_dpin,
                              bool *en_curved, bool *en_input) {
    if (!arg || !*arg) return false;
    *en_hz = false;
    *en_dpin = false;
    *en_curved = false;
    *en_input = false;
    if (strcmp(arg, "none") == 0) return true;

    const char *p = arg;
    int tokens = 0;
    while (*p) {
        while (*p == ',' || *p == ' ') p++;
        if (!*p) break;
        const char *start = p;
        while (*p && *p != ',' && *p != ' ') p++;
        size_t len = (size_t)(p - start);
        tokens++;
        if (len == 2u && strncmp(start, "hz", 2u) == 0) {
            *en_hz = true;
        } else if (len == 4u && strncmp(start, "dpin", 4u) == 0) {
            *en_dpin = true;
        } else if (len == 6u && strncmp(start, "curved", 6u) == 0) {
            *en_curved = true;
        } else if (len == 5u && strncmp(start, "input", 5u) == 0) {
            *en_input = true;
        } else if (len == 2u && strncmp(start, "sf", 2u) == 0) {
            *en_curved = true;
            *en_input = true;
        } else if (len == 3u && strncmp(start, "all", 3u) == 0) {
            *en_hz = true;
            *en_dpin = true;
            *en_curved = true;
            *en_input = true;
        } else {
            return false;
        }
    }
    return tokens > 0;
}

static void print_all_usage(void) {
    fprintf(stderr,
            "Usage: aurahacks-patcher all --out-dir|--cache-dir <dir> "
            "[--modules hz,dpin,curved,input] [--hooks|--pic <sf_hooks_pic.bin>] [--preset C] "
            "[--status-out <patch_status.json>] [--build-fp <fingerprint>] "
            "[--in-sf-so <path>] [--in-fw <path>] [--in-sm <path>] [--in-chi <path>] "
            "[--in-ovr <path>] [--in-chi-override <path>] [--in-xr-ext <path>] "
            "[--in-sf-bin <path>] [--in-libsf <path>] [--in-policy <path>] "
            "[--skip-sf] [--skip-curved] [--skip-input] [--skip-dpin] [--skip-hz]\n");
}

int cmd_all(int argc, char **argv) {
    const char *out_dir = NULL;
    const char *hooks_path = "/data/adb/aurahacks/sf_hooks_pic.bin";
    const char *preset = "C";
    const char *status_out = NULL;
    const char *build_fp = "";

    const char *in_sf_so      = "/system_ext/lib64/libspaceflinger_jni_vulkan.so";
    const char *in_fw         = "/vendor/firmware/lt7911_fw.bin";
    const char *in_sm         = "/vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin";
    const char *in_chi        = "/vendor/lib64/com.qti.chiusecaseselector.so";
    const char *in_ovr        = "/vendor/etc/camera/camxoverridesettings.txt";
    const char *in_chi_ovr    = "/vendor/lib64/hw/com.qti.chi.override.so";
    const char *in_xr_ext     = "/system_ext/framework/com.android.extensions.xr.jar";
    const char *in_sf_bin     = "/system/bin/surfaceflinger";
    const char *in_libsf      = "/system/lib64/libsurfaceflinger.so";
    const char *in_policy     = "/product/etc/xr/runtime_policy_config.json";
    bool explicit_chi_ovr = false;
    bool explicit_xr_ext  = false;

    bool en_hz = true, en_dpin = true, en_curved = true, en_input = true;

    for (int i = 1; i < argc; i++) {
        if ((strcmp(argv[i], "--out-dir") == 0 || strcmp(argv[i], "--cache-dir") == 0) && i + 1 < argc) {
            out_dir = argv[++i];
        } else if (strcmp(argv[i], "--modules") == 0 && i + 1 < argc) {
            if (!parse_modules_csv(argv[++i], &en_hz, &en_dpin, &en_curved, &en_input)) {
                fprintf(stderr, "all: invalid --modules value (expected comma list of hz,dpin,curved,input)\n");
                return 2;
            }
        } else if ((strcmp(argv[i], "--hooks") == 0 || strcmp(argv[i], "--pic") == 0) && i + 1 < argc) {
            hooks_path = argv[++i];
        } else if (strcmp(argv[i], "--preset") == 0 && i + 1 < argc) {
            preset = argv[++i];
        } else if (strcmp(argv[i], "--status-out") == 0 && i + 1 < argc) {
            status_out = argv[++i];
        } else if (strcmp(argv[i], "--build-fp") == 0 && i + 1 < argc) {
            build_fp = argv[++i];
        } else if (strcmp(argv[i], "--in-sf-so") == 0 && i + 1 < argc) {
            in_sf_so = argv[++i];
        } else if (strcmp(argv[i], "--in-fw") == 0 && i + 1 < argc) {
            in_fw = argv[++i];
        } else if (strcmp(argv[i], "--in-sm") == 0 && i + 1 < argc) {
            in_sm = argv[++i];
        } else if (strcmp(argv[i], "--in-chi") == 0 && i + 1 < argc) {
            in_chi = argv[++i];
        } else if (strcmp(argv[i], "--in-ovr") == 0 && i + 1 < argc) {
            in_ovr = argv[++i];
        } else if (strcmp(argv[i], "--in-chi-override") == 0 && i + 1 < argc) {
            in_chi_ovr = argv[++i];
            explicit_chi_ovr = true;
        } else if (strcmp(argv[i], "--in-xr-ext") == 0 && i + 1 < argc) {
            in_xr_ext = argv[++i];
            explicit_xr_ext = true;
        } else if (strcmp(argv[i], "--in-sf-bin") == 0 && i + 1 < argc) {
            in_sf_bin = argv[++i];
        } else if (strcmp(argv[i], "--in-libsf") == 0 && i + 1 < argc) {
            in_libsf = argv[++i];
        } else if (strcmp(argv[i], "--in-policy") == 0 && i + 1 < argc) {
            in_policy = argv[++i];
        } else if (strcmp(argv[i], "--skip-sf") == 0) {
            en_curved = false;
            en_input = false;
        } else if (strcmp(argv[i], "--skip-curved") == 0) {
            en_curved = false;
        } else if (strcmp(argv[i], "--skip-input") == 0) {
            en_input = false;
        } else if (strcmp(argv[i], "--skip-dpin") == 0) {
            en_dpin = false;
        } else if (strcmp(argv[i], "--skip-hz") == 0) {
            en_hz = false;
        } else if (strcmp(argv[i], "-h") == 0 || strcmp(argv[i], "--help") == 0) {
            print_all_usage();
            return 0;
        } else {
            fprintf(stderr, "all: unknown argument: %s\n", argv[i]);
            print_all_usage();
            return 2;
        }
    }

    if (!out_dir) {
        print_all_usage();
        return 2;
    }
    if (patcher_mkdir_p(out_dir, 0755) < 0) {
        fprintf(stderr, "all: failed to create %s: %s\n", out_dir, strerror(errno));
        return 1;
    }

    char sf_out[4096], sf_json_path[4096];
    char dpin_dir[4096], dpin_json_path[4096];
    char hz_dir[4096], hz_json_path[4096];
    snprintf(sf_out, sizeof(sf_out), "%s/sf/libspaceflinger_jni_vulkan.so", out_dir);
    snprintf(sf_json_path, sizeof(sf_json_path), "%s/sf.json", out_dir);
    snprintf(dpin_dir, sizeof(dpin_dir), "%s/dpin", out_dir);
    snprintf(dpin_json_path, sizeof(dpin_json_path), "%s/dpin.json", out_dir);
    snprintf(hz_dir, sizeof(hz_dir), "%s/hz", out_dir);
    snprintf(hz_json_path, sizeof(hz_json_path), "%s/hz.json", out_dir);

    int failures = 0;

    char *sf_json = NULL;
    char *curved_json = NULL;
    char *input_json = NULL;
    if (!en_curved && !en_input) {
        sf_json     = make_status_json("disabled", "disabled by --modules");
        curved_json = make_status_json("disabled", "disabled by --modules");
        input_json  = make_status_json("disabled", "disabled by --modules");
    } else {
        const char *enable_arg = (en_curved && en_input) ? "curved,input"
                               : (en_curved ? "curved" : "input");
        char *sf_argv[] = {
            "sf",
            "--in", (char *)in_sf_so,
            "--hooks", (char *)hooks_path,
            "--enable", (char *)enable_arg,
            "--out", sf_out,
            "--json-out", sf_json_path,
            NULL
        };
        int rc = cmd_sf(11, sf_argv);
        if (rc != 0) failures++;
        sf_json = read_trimmed_json(sf_json_path, rc == 0 ? "ok" : "failed",
                                    rc == 0 ? "" : "sf patcher failed");
        curved_json = extract_nested_obj(sf_json, "curved",
                                         en_curved ? (rc == 0 ? "ok" : "failed") : "disabled",
                                         en_curved ? "" : "disabled");
        input_json  = extract_nested_obj(sf_json, "input",
                                         en_input ? (rc == 0 ? "ok" : "failed") : "disabled",
                                         en_input ? "" : "disabled");
    }

    char *dpin_json = NULL;
    if (!en_dpin) {
        dpin_json = make_status_json("disabled", "disabled by --modules");
    } else {
        char *dpin_argv[24];
        int dpin_argc = 0;
        dpin_argv[dpin_argc++] = "dpin";
        dpin_argv[dpin_argc++] = "--preset";
        dpin_argv[dpin_argc++] = (char *)preset;
        dpin_argv[dpin_argc++] = "--in-fw";
        dpin_argv[dpin_argc++] = (char *)in_fw;
        dpin_argv[dpin_argc++] = "--in-sm";
        dpin_argv[dpin_argc++] = (char *)in_sm;
        dpin_argv[dpin_argc++] = "--in-chi";
        dpin_argv[dpin_argc++] = (char *)in_chi;
        dpin_argv[dpin_argc++] = "--in-ovr";
        dpin_argv[dpin_argc++] = (char *)in_ovr;
        if (explicit_chi_ovr || (in_chi_ovr && access(in_chi_ovr, R_OK) == 0)) {
            dpin_argv[dpin_argc++] = "--in-chi-override";
            dpin_argv[dpin_argc++] = (char *)in_chi_ovr;
        }
        if (explicit_xr_ext || (in_xr_ext && access(in_xr_ext, R_OK) == 0)) {
            dpin_argv[dpin_argc++] = "--in-xr-ext";
            dpin_argv[dpin_argc++] = (char *)in_xr_ext;
        }
        dpin_argv[dpin_argc++] = "--out-dir";
        dpin_argv[dpin_argc++] = dpin_dir;
        dpin_argv[dpin_argc++] = "--json-out";
        dpin_argv[dpin_argc++] = dpin_json_path;
        dpin_argv[dpin_argc] = NULL;
        int rc = cmd_dpin(dpin_argc, dpin_argv);
        if (rc != 0) failures++;
        dpin_json = read_trimmed_json(dpin_json_path, rc == 0 ? "ok" : "failed",
                                      rc == 0 ? "" : "dpin patcher failed");
    }

    char *hz_json = NULL;
    if (!en_hz) {
        hz_json = make_status_json("disabled", "disabled by --modules");
    } else {
        char *hz_argv[] = {
            "hz",
            "--in-sf", (char *)in_sf_bin,
            "--in-libsf", (char *)in_libsf,
            "--in-policy", (char *)in_policy,
            "--out-dir", hz_dir,
            "--json-out", hz_json_path,
            NULL
        };
        int rc = cmd_hz(11, hz_argv);
        if (rc != 0) failures++;
        hz_json = read_trimmed_json(hz_json_path, rc == 0 ? "ok" : "failed",
                                    rc == 0 ? "" : "hz patcher failed");
    }

    char esc_fp[512];
    patcher_json_escape(build_fp, esc_fp, sizeof(esc_fp));

    size_t combined_cap = strlen(esc_fp) +
                          (sf_json ? strlen(sf_json) : 16u) +
                          (curved_json ? strlen(curved_json) : 16u) +
                          (input_json ? strlen(input_json) : 16u) +
                          (dpin_json ? strlen(dpin_json) : 16u) +
                          (hz_json ? strlen(hz_json) : 16u) + 320u;
    char *combined = (char *)malloc(combined_cap);
    if (combined) {
        int n = snprintf(combined, combined_cap,
                         "{\"build_fp\":\"%s\",\"sf\":%s,\"curved\":%s,\"input\":%s,\"dpin\":%s,\"hz\":%s}\n",
                         esc_fp,
                         sf_json ? sf_json : "{\"status\":\"failed\"}",
                         curved_json ? curved_json : "{\"status\":\"failed\"}",
                         input_json ? input_json : "{\"status\":\"failed\"}",
                         dpin_json ? dpin_json : "{\"status\":\"failed\"}",
                         hz_json ? hz_json : "{\"status\":\"failed\"}");
        if (n > 0) {
            if (status_out && *status_out) {
                (void)write_file_atomic(status_out, (const uint8_t *)combined, (size_t)n, 0644);
            }
            fputs(combined, stdout);
        }
        free(combined);
    }

    free(sf_json);
    free(curved_json);
    free(input_json);
    free(dpin_json);
    free(hz_json);
    return failures == 0 ? 0 : 1;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        print_usage();
        return 2;
    }

    const char *sub = argv[1];
    if (strcmp(sub, "-h") == 0 || strcmp(sub, "--help") == 0) {
        print_usage();
        return 0;
    }
    if (strcmp(sub, "-v") == 0 || strcmp(sub, "--version") == 0) {
        printf("aurahacks-patcher %s\n", AURAHACKS_PATCHER_VERSION);
        return 0;
    }

    int sub_argc = argc - 1;
    char **sub_argv = argv + 1;

    if (strcmp(sub, "sf") == 0)          return cmd_sf(sub_argc, sub_argv);
    if (strcmp(sub, "dpin") == 0)        return cmd_dpin(sub_argc, sub_argv);
    if (strcmp(sub, "hz") == 0)          return cmd_hz(sub_argc, sub_argv);
    if (strcmp(sub, "ota-status") == 0)  return cmd_ota_status(sub_argc, sub_argv);
    if (strcmp(sub, "ota-prepare") == 0) return cmd_ota_prepare(sub_argc, sub_argv);
    if (strcmp(sub, "all") == 0)         return cmd_all(sub_argc, sub_argv);

    fprintf(stderr, "aurahacks-patcher: unknown subcommand '%s'\n", sub);
    print_usage();
    return 2;
}
