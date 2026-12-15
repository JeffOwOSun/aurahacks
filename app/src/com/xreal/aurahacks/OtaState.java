package com.xreal.aurahacks;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java state models and zero-dependency JSON / SHA256SUMS / GitHub Releases parser
 * for AuraHacks v4 Self-Healing OTA Guardian and PC-free Self-Updater.
 *
 * Intentionally has ZERO android.* or org.json.* dependencies so OtaStateTest runs
 * directly on standard JVM (javac/java) without android.jar.
 */
public final class OtaState {

    public static final String GITHUB_LATEST_RELEASE_URL =
            "https://api.github.com/repos/JeffOwOSun/aurahacks/releases/latest";
    public static final String UPD_PREFIX_TMP = "/data/local/tmp/aurahacks_upd_";
    public static final String UPD_PREFIX_CACHE = "/data/user/0/com.xreal.aurahacks/cache/";

    private OtaState() {}

    public enum Health {
        GREEN,
        YELLOW,
        RED
    }

    public static final class SubsystemStatus {
        public final String status;
        public final String reason;
        public final String stockSha;
        public final String patchedSha;
        public final String buildFp;

        public SubsystemStatus(String status, String reason, String stockSha, String patchedSha, String buildFp) {
            this.status = nonNull(status);
            this.reason = nonNull(reason);
            this.stockSha = nonNull(stockSha);
            this.patchedSha = nonNull(patchedSha);
            this.buildFp = nonNull(buildFp);
        }

        public static SubsystemStatus unknown() {
            return new SubsystemStatus("unknown", "", "", "", "");
        }

        public Health health() {
            String s = status.toLowerCase(Locale.US);
            if ("ok".equals(s) || "cached".equals(s)) return Health.GREEN;
            if ("failed".equals(s) || "error".equals(s)) return Health.RED;
            return Health.YELLOW;
        }

        public boolean isPartial() {
            return "partial".equalsIgnoreCase(status);
        }

        public String statusLabel() {
            String s = status.toLowerCase(Locale.US);
            if ("ok".equals(s)) return "已自愈激活 ✓";
            if ("cached".equals(s)) return "已激活 (缓存) ✓";
            if ("partial".equals(s)) return "部分激活 (单插件降级) ⚠";
            if ("skipped".equals(s)) return "已跳过（原厂安全回退）";
            if ("disabled".equals(s)) return "已禁用";
            if ("failed".equals(s) || "error".equals(s)) return "补丁失败（已安全回退原厂）";
            return "未检测";
        }
    }

    public static final class PatchStatus {
        public final String buildFp;
        public final SubsystemStatus sf;
        public final SubsystemStatus curved;
        public final SubsystemStatus input;
        public final SubsystemStatus dpin;
        public final SubsystemStatus hz;

        public PatchStatus(String buildFp, SubsystemStatus sf,
                           SubsystemStatus curved, SubsystemStatus input,
                           SubsystemStatus dpin, SubsystemStatus hz) {
            this.buildFp = nonNull(buildFp);
            this.sf = sf != null ? sf : SubsystemStatus.unknown();
            this.curved = curved != null ? curved : SubsystemStatus.unknown();
            this.input = input != null ? input : SubsystemStatus.unknown();
            this.dpin = dpin != null ? dpin : SubsystemStatus.unknown();
            this.hz = hz != null ? hz : SubsystemStatus.unknown();
        }

        public PatchStatus(String buildFp, SubsystemStatus sf, SubsystemStatus dpin, SubsystemStatus hz) {
            this(buildFp, sf, SubsystemStatus.unknown(), SubsystemStatus.unknown(), dpin, hz);
        }

        public static PatchStatus empty() {
            return new PatchStatus("", SubsystemStatus.unknown(), SubsystemStatus.unknown(),
                    SubsystemStatus.unknown(), SubsystemStatus.unknown(), SubsystemStatus.unknown());
        }

        public SubsystemStatus effectiveCurved() {
            if (!"unknown".equalsIgnoreCase(curved.status) || !curved.reason.isEmpty()) return curved;
            if (!"unknown".equalsIgnoreCase(sf.status)) return sf;
            return curved;
        }

        public SubsystemStatus effectiveInput() {
            if (!"unknown".equalsIgnoreCase(input.status) || !input.reason.isEmpty()) return input;
            if (!"unknown".equalsIgnoreCase(sf.status)) return sf;
            return input;
        }
    }

    public static final class OtaStatus {
        public boolean loaded;
        public boolean patcherInstalled;
        public String error = "";
        public String activeSlot = "";
        public String inactiveSlot = "";
        public String currentBuild = "";
        public String currentFp = "";
        public String activeOsVersion = "";
        public String activePatchLevel = "";
        public String activeKmi = "";
        public boolean activeHasKsu;
        public boolean activeHasHid;
        public boolean otaStaged;
        public String stagedBuild = "";
        public String inactiveOsVersion = "";
        public String inactivePatchLevel = "";
        public String inactiveKmi = "";
        public boolean inactiveHasKsu;
        public boolean kmiCompatible;
        public boolean prepared;
        public String preparedSlot = "";
        public String preparedBuild = "";
        public String backupPath = "";
        public PatchStatus patchStatus = PatchStatus.empty();

        public boolean needsOtaWarning() {
            return loaded && otaStaged && !prepared;
        }

        public boolean canPrepareOta() {
            return loaded && patcherInstalled && otaStaged && kmiCompatible && activeHasKsu && !prepared;
        }

        public boolean canRebootToNewSlot() {
            return loaded && otaStaged && prepared;
        }

        public Health kernelSuHidHealth() {
            if (!loaded) return Health.YELLOW;
            if (activeHasKsu && activeHasHid) return Health.GREEN;
            if (activeHasKsu) return Health.YELLOW;
            return Health.RED;
        }

        public String stagedBuildDisplay() {
            if (!stagedBuild.isEmpty()) return stagedBuild;
            if (!inactivePatchLevel.isEmpty()) return "Patch " + inactivePatchLevel;
            return "Pending build";
        }

        public String overviewWarningText() {
            return "⚠️ 检测到后台已下载系统更新 (" + stagedBuildDisplay()
                    + ")，重启前请先点击保留 Root 与无痛迁移";
        }
    }

    public static final class OtaPrepareResult {
        public final boolean ok;
        public final String reason;
        public final String targetSlot;
        public final String stagedBuild;
        public final String kmi;
        public final String backupPath;
        public final String writtenSha256;

        public OtaPrepareResult(boolean ok, String reason, String targetSlot, String stagedBuild,
                                String kmi, String backupPath, String writtenSha256) {
            this.ok = ok;
            this.reason = nonNull(reason);
            this.targetSlot = nonNull(targetSlot);
            this.stagedBuild = nonNull(stagedBuild);
            this.kmi = nonNull(kmi);
            this.backupPath = nonNull(backupPath);
            this.writtenSha256 = nonNull(writtenSha256);
        }
    }

    public static final class ReleaseInfo {
        public final String tagName;
        public final String name;
        public final String publishedAt;
        public final String body;
        public final String htmlUrl;
        public final String suiteZipName;
        public final String suiteZipUrl;
        public final long suiteZipSize;
        public final String apkName;
        public final String apkUrl;
        public final long apkSize;
        public final String shaSumsUrl;

        public ReleaseInfo(String tagName, String name, String publishedAt, String body, String htmlUrl,
                           String suiteZipName, String suiteZipUrl, long suiteZipSize,
                           String apkName, String apkUrl, long apkSize, String shaSumsUrl) {
            this.tagName = nonNull(tagName);
            this.name = nonNull(name);
            this.publishedAt = nonNull(publishedAt);
            this.body = nonNull(body);
            this.htmlUrl = nonNull(htmlUrl);
            this.suiteZipName = nonNull(suiteZipName);
            this.suiteZipUrl = nonNull(suiteZipUrl);
            this.suiteZipSize = Math.max(0L, suiteZipSize);
            this.apkName = nonNull(apkName);
            this.apkUrl = nonNull(apkUrl);
            this.apkSize = Math.max(0L, apkSize);
            this.shaSumsUrl = nonNull(shaSumsUrl);
        }

        public boolean hasSuiteZip() {
            return !suiteZipUrl.isEmpty();
        }

        public boolean hasApk() {
            return !apkUrl.isEmpty();
        }

        public boolean hasInstallableAsset() {
            return hasSuiteZip() || hasApk();
        }
    }

    // ---------------- High-Level Parsers ----------------

    public static PatchStatus parsePatchStatusMap(Map<String, Object> map) {
        if (map == null) return PatchStatus.empty();
        String fp = getString(map, "build_fp", "");
        Map<String, Object> sfObj = getObject(map, "sf");
        SubsystemStatus sf = parseSubsystem(sfObj);
        Map<String, Object> curvedObj = getObject(map, "curved");
        if (curvedObj == null && sfObj != null) curvedObj = getObject(sfObj, "curved");
        Map<String, Object> inputObj = getObject(map, "input");
        if (inputObj == null && sfObj != null) inputObj = getObject(sfObj, "input");
        SubsystemStatus curved = parseSubsystem(curvedObj);
        SubsystemStatus input = parseSubsystem(inputObj);
        SubsystemStatus dpin = parseSubsystem(getObject(map, "dpin"));
        SubsystemStatus hz = parseSubsystem(getObject(map, "hz"));
        return new PatchStatus(fp, sf, curved, input, dpin, hz);
    }

    public static PatchStatus parsePatchStatusJson(String json) {
        Map<String, Object> root = parseJsonObject(json);
        return parsePatchStatusMap(root);
    }

    private static SubsystemStatus parseSubsystem(Map<String, Object> m) {
        if (m == null) return SubsystemStatus.unknown();
        return new SubsystemStatus(
                getString(m, "status", "unknown"),
                getString(m, "reason", ""),
                getString(m, "stock_sha", ""),
                getString(m, "patched_sha", ""),
                getString(m, "build_fp", "")
        );
    }

    public static OtaStatus parseOtaStatusJson(String json) {
        OtaStatus st = new OtaStatus();
        st.loaded = true;
        Map<String, Object> root = parseJsonObject(json);
        if (root == null) {
            st.error = "Invalid OTA status JSON";
            return st;
        }
        st.patcherInstalled = getBool(root, "patcher_installed", false);
        st.error = getString(root, "error", "");
        st.activeSlot = getString(root, "active_slot", "");
        st.inactiveSlot = getString(root, "inactive_slot", "");
        st.currentBuild = getString(root, "current_build", "");
        st.currentFp = getString(root, "current_fp", "");
        st.activeOsVersion = getString(root, "active_os_version", "");
        st.activePatchLevel = getString(root, "active_patch_level", "");
        st.activeKmi = getString(root, "active_kmi", "");
        st.activeHasKsu = getBool(root, "active_has_ksu", false);
        st.activeHasHid = getBool(root, "active_has_hid", false);
        st.otaStaged = getBool(root, "ota_staged", false);
        st.stagedBuild = getString(root, "staged_build", "");
        st.inactiveOsVersion = getString(root, "inactive_os_version", "");
        st.inactivePatchLevel = getString(root, "inactive_patch_level", "");
        st.inactiveKmi = getString(root, "inactive_kmi", "");
        st.inactiveHasKsu = getBool(root, "inactive_has_ksu", false);
        st.kmiCompatible = getBool(root, "kmi_compatible", false);
        st.prepared = getBool(root, "prepared", false);
        st.preparedSlot = getString(root, "prepared_slot", "");
        st.preparedBuild = getString(root, "prepared_build", "");
        st.backupPath = getString(root, "backup_path", "");
        st.patchStatus = parsePatchStatusMap(getObject(root, "patch_status"));
        return st;
    }

    public static OtaPrepareResult parsePrepareResponse(String line) {
        if (line == null) {
            return new OtaPrepareResult(false, "Empty response", "", "", "", "", "");
        }
        String body = line.trim();
        boolean daemonOk = true;
        if (body.startsWith("OTA_PREP_RES ")) {
            String rest = body.substring("OTA_PREP_RES ".length()).trim();
            int sp = rest.indexOf(' ');
            if (sp <= 0) {
                return new OtaPrepareResult(false, "Malformed response: " + body, "", "", "", "", "");
            }
            daemonOk = "1".equals(rest.substring(0, sp).trim());
            body = rest.substring(sp + 1).trim();
        }
        Map<String, Object> root = parseJsonObject(body);
        if (root == null) {
            return new OtaPrepareResult(false, "JSON parse error: " + body, "", "", "", "", "");
        }
        boolean jsonOk = getBool(root, "ok", false);
        boolean ok = daemonOk && jsonOk;
        String reason = getString(root, "reason", ok ? "" : "Prepare failed");
        return new OtaPrepareResult(
                ok,
                reason,
                getString(root, "target_slot", ""),
                getString(root, "staged_build", ""),
                getString(root, "kmi", ""),
                getString(root, "backup_path", ""),
                getString(root, "written_sha256", "")
        );
    }

    public static ReleaseInfo parseGitHubReleaseJson(String json) {
        Map<String, Object> root = parseJsonObject(json);
        if (root == null) return null;
        String tag = getString(root, "tag_name", "");
        if (tag.isEmpty()) return null;
        String name = getString(root, "name", tag);
        String pub = getString(root, "published_at", "");
        String body = getString(root, "body", "");
        String htmlUrl = getString(root, "html_url", "");

        String suiteName = "", suiteUrl = "";
        long suiteSize = 0L;
        String apkName = "", apkUrl = "";
        long apkSize = 0L;
        String shaUrl = "";

        List<Object> assets = getArray(root, "assets");
        if (assets != null) {
            for (Object item : assets) {
                if (!(item instanceof Map)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> a = (Map<String, Object>) item;
                String aname = getString(a, "name", "");
                String url = getString(a, "browser_download_url", "");
                long size = getLong(a, "size", 0L);
                if (!isSafeHttpsUrl(url)) continue;

                String lower = aname.toLowerCase(Locale.US);
                if ("aurahacks-suite-v4.zip".equals(lower)) {
                    suiteName = aname;
                    suiteUrl = url;
                    suiteSize = size;
                } else if (suiteUrl.isEmpty() && lower.startsWith("aurahacks-suite") && lower.endsWith(".zip")) {
                    suiteName = aname;
                    suiteUrl = url;
                    suiteSize = size;
                } else if ("aurahacks.apk".equals(lower)) {
                    apkName = aname;
                    apkUrl = url;
                    apkSize = size;
                } else if (apkUrl.isEmpty() && lower.startsWith("aurahacks") && lower.endsWith(".apk")) {
                    apkName = aname;
                    apkUrl = url;
                    apkSize = size;
                } else if ("sha256sums.txt".equals(lower)) {
                    shaUrl = url;
                }
            }
        }
        return new ReleaseInfo(tag, name, pub, body, htmlUrl,
                suiteName, suiteUrl, suiteSize, apkName, apkUrl, apkSize, shaUrl);
    }

    public static Map<String, String> parseSha256Sums(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyMap();
        Map<String, String> map = new LinkedHashMap<>();
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int sp = -1;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == ' ' || c == '\t') {
                    sp = i;
                    break;
                }
            }
            if (sp != 64) continue;
            String hash = line.substring(0, 64).toLowerCase(Locale.US);
            if (!isHex64(hash)) continue;
            String fname = line.substring(sp).trim();
            if (fname.startsWith("*")) fname = fname.substring(1).trim();
            int slash = fname.lastIndexOf('/');
            if (slash >= 0) fname = fname.substring(slash + 1);
            if (!fname.isEmpty()) {
                map.put(fname, hash);
            }
        }
        return map;
    }

    public static boolean verifySha256Hex(String expectedHex, String actualHex) {
        if (expectedHex == null || actualHex == null) return false;
        String e = expectedHex.trim().toLowerCase(Locale.US);
        String a = actualHex.trim().toLowerCase(Locale.US);
        if (!isHex64(e) || !isHex64(a)) return false;
        int diff = 0;
        for (int i = 0; i < 64; i++) {
            diff |= (e.charAt(i) ^ a.charAt(i));
        }
        return diff == 0;
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(data != null ? data : new byte[0]);
            return toHex(dig);
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    public static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    public static String shortSha(String sha) {
        if (sha == null || sha.isEmpty()) return "-";
        return sha.length() <= 12 ? sha : sha.substring(0, 12);
    }

    // ---------------- Version Comparison & Safety Helpers ----------------

    public static int compareVersions(String v1, String v2) {
        String a = stripVersionPrefix(v1);
        String b = stripVersionPrefix(v2);
        String aCore = a.split("[-+]", 2)[0];
        String bCore = b.split("[-+]", 2)[0];
        String[] ap = aCore.isEmpty() ? new String[0] : aCore.split("\\.");
        String[] bp = bCore.isEmpty() ? new String[0] : bCore.split("\\.");
        int n = Math.max(ap.length, bp.length);
        for (int i = 0; i < n; i++) {
            int ai = i < ap.length ? parseIntPrefix(ap[i]) : 0;
            int bi = i < bp.length ? parseIntPrefix(bp[i]) : 0;
            if (ai != bi) return Integer.compare(ai, bi);
        }
        boolean aPre = a.contains("-");
        boolean bPre = b.contains("-");
        if (aPre && !bPre) return -1;
        if (!aPre && bPre) return 1;
        return a.compareTo(b);
    }

    public static boolean isNewerVersion(String remoteTag, String localVersion) {
        if (remoteTag == null || remoteTag.trim().isEmpty()) return false;
        if (localVersion == null || localVersion.trim().isEmpty()) return true;
        return compareVersions(remoteTag, localVersion) > 0;
    }

    public static boolean isSafeSelfUpdatePath(String path, String requiredExt) {
        if (path == null || path.isEmpty() || path.length() >= 256) return false;
        if (!(path.startsWith(UPD_PREFIX_TMP) || path.startsWith(UPD_PREFIX_CACHE))) return false;
        if (path.contains("..") || path.contains("//")) return false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '_' || c == '-';
            if (!ok) return false;
        }
        if (requiredExt != null && !requiredExt.isEmpty()) {
            return path.length() > requiredExt.length() && path.endsWith(requiredExt);
        }
        return true;
    }

    public static String normalizeCachePath(String path) {
        if (path == null) return "";
        if (path.startsWith("/data/data/com.xreal.aurahacks/cache/")) {
            return UPD_PREFIX_CACHE + path.substring("/data/data/com.xreal.aurahacks/cache/".length());
        }
        return path;
    }

    public static String buildSelfUpdateCmd(String suiteZipPath, String apkPath) {
        String z = (suiteZipPath == null || suiteZipPath.isEmpty()) ? "-" : normalizeCachePath(suiteZipPath);
        String a = (apkPath == null || apkPath.isEmpty()) ? "-" : normalizeCachePath(apkPath);
        if ("-".equals(z) && "-".equals(a)) return null;
        if (!"-".equals(z) && !isSafeSelfUpdatePath(z, ".zip")) return null;
        if (!"-".equals(a) && !isSafeSelfUpdatePath(a, ".apk")) return null;
        return "SELF_UPDATE " + z + " " + a;
    }

    private static boolean isSafeHttpsUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        return url.length() > "https://".length() && !url.contains(" ") && !url.contains("\n") && !url.contains("\r");
    }

    private static boolean isHex64(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }

    private static String stripVersionPrefix(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    private static int parseIntPrefix(String s) {
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') break;
            val = val * 10 + (c - '0');
        }
        return val;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    // ---------------- Minimal RFC-8259 Pure-Java JSON Parser ----------------

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseJsonObject(String json) {
        if (json == null) return null;
        try {
            JsonParser p = new JsonParser(json);
            Object v = p.parse();
            if (v instanceof Map) {
                return (Map<String, Object>) v;
            }
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String getString(Map<String, Object> m, String key, String def) {
        Object v = m.get(key);
        if (v instanceof String) return (String) v;
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return def;
    }

    private static boolean getBool(Map<String, Object> m, String key, boolean def) {
        Object v = m.get(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase(Locale.US);
            if ("true".equals(s) || "1".equals(s)) return true;
            if ("false".equals(s) || "0".equals(s)) return false;
        }
        return def;
    }

    private static long getLong(Map<String, Object> m, String key, long def) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> getObject(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Map) return (Map<String, Object>) v;
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> getArray(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof List) return (List<Object>) v;
        return null;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private final int len;
        private int pos;

        JsonParser(String src) {
            this.src = src;
            this.len = src.length();
            this.pos = 0;
        }

        Object parse() {
            skipWs();
            Object v = parseValue(0);
            skipWs();
            if (pos != len) throw new IllegalArgumentException("Trailing JSON content at " + pos);
            return v;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nesting too deep");
            skipWs();
            if (pos >= len) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = src.charAt(pos);
            if (c == '{') return parseObject(depth + 1);
            if (c == '[') return parseArray(depth + 1);
            if (c == '"') return parseString();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
            throw new IllegalArgumentException("Unexpected char '" + c + "' at " + pos);
        }

        private Map<String, Object> parseObject(int depth) {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < len && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= len || src.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected object key at " + pos);
                }
                String key = parseString();
                skipWs();
                if (pos >= len || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                Object val = parseValue(depth);
                map.put(key, val);
                skipWs();
                if (pos >= len) throw new IllegalArgumentException("Unterminated object");
                char ch = src.charAt(pos++);
                if (ch == '}') return map;
                if (ch != ',') throw new IllegalArgumentException("Expected ',' or '}' at " + (pos - 1));
            }
        }

        private List<Object> parseArray(int depth) {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < len && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWs();
                if (pos >= len) throw new IllegalArgumentException("Unterminated array");
                char ch = src.charAt(pos++);
                if (ch == ']') return list;
                if (ch != ',') throw new IllegalArgumentException("Expected ',' or ']' at " + (pos - 1));
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= len) throw new IllegalArgumentException("Unterminated escape");
                    char e = src.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > len) throw new IllegalArgumentException("Short unicode escape");
                            int code = Integer.parseInt(src.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Invalid escape \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            boolean isFloat = false;
            if (src.charAt(pos) == '-') pos++;
            while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
            if (pos < len && src.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
            }
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
            }
            String num = src.substring(start, pos);
            return isFloat ? Double.valueOf(Double.parseDouble(num)) : Long.valueOf(Long.parseLong(num));
        }

        private void expect(String lit) {
            if (!src.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected " + lit + " at " + pos);
            }
            pos += lit.length();
        }

        private void skipWs() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }
    }
}
