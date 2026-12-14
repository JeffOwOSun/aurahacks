import com.xreal.aurahacks.OtaState;
import com.xreal.aurahacks.OtaState.Health;
import com.xreal.aurahacks.OtaState.OtaPrepareResult;
import com.xreal.aurahacks.OtaState.OtaStatus;
import com.xreal.aurahacks.OtaState.PatchStatus;
import com.xreal.aurahacks.OtaState.ReleaseInfo;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Comprehensive pure-JVM unit tests for OtaState (JSON parser, ota-status,
 * ota-prepare, patch_status.json, GitHub Releases API, SHA256SUMS.txt,
 * semver comparisons, and strict SELF_UPDATE path validation).
 */
public final class OtaStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL (expected false): " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if ((expected == null && actual != null) || (expected != null && !expected.equals(actual))) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        testOtaStatusPendingAndSubsystems();
        testOtaStatusPreparedAndKmiMismatch();
        testOtaStatusFallbackAndMalformed();
        testStandalonePatchStatusJson();
        testDecoupledCurvedInputAndPartialFallback();
        testPrepareResponseParsing();
        testGitHubReleaseJsonParsing();
        testSha256SumsAndVerify();
        testVersionComparisons();
        testSelfUpdatePathSecurity();
        System.out.println("ALL_OTA_STATE_TESTS_PASSED");
    }

    private static void testOtaStatusPendingAndSubsystems() {
        String json = "{"
                + "\"patcher_installed\":true,"
                + "\"active_slot\":\"_b\","
                + "\"inactive_slot\":\"_a\","
                + "\"current_build\":\"UXP4.261012.001.O5\","
                + "\"current_fp\":\"xreal/axrpuck/axrpuck:14/UXP4.261012.001.O5/123:user/release-keys\","
                + "\"active_os_version\":\"14.0.0\","
                + "\"active_patch_level\":\"2026-10\","
                + "\"active_kmi\":\"6.1.162-android14-11\","
                + "\"active_has_ksu\":true,"
                + "\"active_has_hid\":true,"
                + "\"ota_staged\":true,"
                + "\"staged_build\":\"UXP4.261122.001.O5\","
                + "\"inactive_os_version\":\"14.0.0\","
                + "\"inactive_patch_level\":\"2026-11\","
                + "\"inactive_kmi\":\"6.1.162-android14-11\","
                + "\"inactive_has_ksu\":false,"
                + "\"kmi_compatible\":true,"
                + "\"prepared\":false,"
                + "\"prepared_slot\":\"\","
                + "\"prepared_build\":\"\","
                + "\"backup_path\":\"\","
                + "\"patch_status\":{"
                + "  \"build_fp\":\"xreal/axrpuck/axrpuck:14/UXP4.261012.001.O5/123:user/release-keys\","
                + "  \"sf\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"aaaa111122223333\",\"patched_sha\":\"bbbb444455556666\",\"build_fp\":\"fp1\"},"
                + "  \"dpin\":{\"status\":\"cached\",\"reason\":\"\",\"stock_sha\":\"cccc\",\"patched_sha\":\"dddd\",\"build_fp\":\"fp1\"},"
                + "  \"hz\":{\"status\":\"failed\",\"reason\":\"H1 signature missing\",\"stock_sha\":\"eeee\",\"patched_sha\":\"\",\"build_fp\":\"fp1\"}"
                + "}"
                + "}";

        OtaStatus st = OtaState.parseOtaStatusJson(json);
        assertTrue(st.loaded, "loaded");
        assertTrue(st.patcherInstalled, "patcherInstalled");
        assertEquals("", st.error, "no error");
        assertEquals("_b", st.activeSlot, "activeSlot");
        assertEquals("_a", st.inactiveSlot, "inactiveSlot");
        assertEquals("UXP4.261012.001.O5", st.currentBuild, "currentBuild");
        assertEquals("14.0.0", st.activeOsVersion, "activeOsVersion");
        assertEquals("2026-10", st.activePatchLevel, "activePatchLevel");
        assertEquals("6.1.162-android14-11", st.activeKmi, "activeKmi");
        assertTrue(st.activeHasKsu && st.activeHasHid, "ksu & hid active");
        assertEquals(Health.GREEN, st.kernelSuHidHealth(), "ksu+hid green");

        assertTrue(st.otaStaged, "otaStaged");
        assertEquals("UXP4.261122.001.O5", st.stagedBuild, "stagedBuild");
        assertEquals("2026-11", st.inactivePatchLevel, "inactivePatchLevel");
        assertEquals("6.1.162-android14-11", st.inactiveKmi, "inactiveKmi");
        assertFalse(st.inactiveHasKsu, "inactiveHasKsu false");
        assertTrue(st.kmiCompatible, "kmiCompatible");
        assertFalse(st.prepared, "prepared false");

        assertTrue(st.needsOtaWarning(), "needsOtaWarning when staged && !prepared");
        assertTrue(st.canPrepareOta(), "canPrepareOta");
        assertFalse(st.canRebootToNewSlot(), "reboot locked before prepare");
        assertTrue(st.overviewWarningText().contains("UXP4.261122.001.O5"), "overview warning contains build");
        assertTrue(st.overviewWarningText().contains("保留 Root"), "overview warning text");

        assertEquals(Health.GREEN, st.patchStatus.sf.health(), "sf ok -> green");
        assertEquals("aaaa11112222", OtaState.shortSha(st.patchStatus.sf.stockSha), "shortSha");
        assertEquals(Health.GREEN, st.patchStatus.dpin.health(), "dpin cached -> green");
        assertEquals(Health.RED, st.patchStatus.hz.health(), "hz failed -> red");
        assertEquals("H1 signature missing", st.patchStatus.hz.reason, "hz fail reason");
    }

    private static void testOtaStatusPreparedAndKmiMismatch() {
        String preparedJson = "{"
                + "\"patcher_installed\":true,"
                + "\"active_slot\":\"_b\",\"inactive_slot\":\"_a\","
                + "\"active_has_ksu\":true,\"active_has_hid\":false,"
                + "\"ota_staged\":true,\"staged_build\":\"UXP4.261122.001.O5\","
                + "\"kmi_compatible\":true,\"prepared\":true,"
                + "\"prepared_slot\":\"_a\",\"prepared_build\":\"UXP4.261122.001.O5\","
                + "\"backup_path\":\"/data/adb/aurahacks/backups/boot_a_UXP4.261122.001.O5.img\""
                + "}";
        OtaStatus st = OtaState.parseOtaStatusJson(preparedJson);
        assertFalse(st.needsOtaWarning(), "no warning once prepared");
        assertFalse(st.canPrepareOta(), "no duplicate prepare");
        assertTrue(st.canRebootToNewSlot(), "reboot unlocked once prepared");
        assertEquals(Health.YELLOW, st.kernelSuHidHealth(), "ksu ok + hid missing -> yellow");
        assertEquals("/data/adb/aurahacks/backups/boot_a_UXP4.261122.001.O5.img", st.backupPath, "backupPath");

        String kmiMismatch = "{"
                + "\"patcher_installed\":true,"
                + "\"active_kmi\":\"6.1.162-android14-11\","
                + "\"inactive_kmi\":\"6.6.30-android15-8\","
                + "\"active_has_ksu\":true,"
                + "\"ota_staged\":true,\"staged_build\":\"UXP5.270101.001\","
                + "\"kmi_compatible\":false,\"prepared\":false"
                + "}";
        OtaStatus st2 = OtaState.parseOtaStatusJson(kmiMismatch);
        assertTrue(st2.needsOtaWarning(), "still warns on KMI mismatch");
        assertFalse(st2.canPrepareOta(), "blocks prepare on KMI mismatch");
        assertFalse(st2.canRebootToNewSlot(), "reboot still locked");
    }

    private static void testOtaStatusFallbackAndMalformed() {
        OtaStatus fb = OtaState.parseOtaStatusJson("{\"patcher_installed\":false}");
        assertTrue(fb.loaded, "fallback loaded");
        assertFalse(fb.patcherInstalled, "patcherInstalled false");
        assertFalse(fb.needsOtaWarning(), "no warning");
        assertFalse(fb.canPrepareOta(), "cannot prepare without patcher");
        assertEquals(Health.RED, fb.kernelSuHidHealth(), "no ksu -> red");

        OtaStatus bad = OtaState.parseOtaStatusJson("{not valid json");
        assertTrue(bad.loaded, "bad marked loaded");
        assertFalse(bad.error.isEmpty(), "bad reports error");
        assertFalse(bad.canPrepareOta(), "bad fail-closed");
        assertFalse(bad.canRebootToNewSlot(), "bad reboot fail-closed");

        OtaStatus nil = OtaState.parseOtaStatusJson(null);
        assertFalse(nil.error.isEmpty(), "null reports error");
    }

    private static void testStandalonePatchStatusJson() {
        String psJson = "{"
                + "\"build_fp\":\"fp-2026-12\","
                + "\"sf\":{\"status\":\"skipped\",\"reason\":\"ABI mismatch: \\\"PanelRenderer+0x1b4\\\" \\u5931\\u8d25\"},"
                + "\"dpin\":{\"status\":\"disabled\",\"reason\":\"user opt-out\"},"
                + "\"hz\":{\"status\":\"ok\",\"stock_sha\":\"1111\",\"patched_sha\":\"2222\"}"
                + "}";
        PatchStatus ps = OtaState.parsePatchStatusJson(psJson);
        assertEquals("fp-2026-12", ps.buildFp, "buildFp");
        assertEquals(Health.YELLOW, ps.sf.health(), "skipped -> yellow");
        assertEquals("ABI mismatch: \"PanelRenderer+0x1b4\" 失败", ps.sf.reason, "json escapes + unicode");
        assertEquals(Health.YELLOW, ps.dpin.health(), "disabled -> yellow");
        assertEquals(Health.GREEN, ps.hz.health(), "ok -> green");
        // Legacy 3-key patch_status omits curved/input -> unknown (effective falls back to sf)
        assertEquals("unknown", ps.curved.status, "legacy missing curved is unknown");
        assertEquals("unknown", ps.input.status, "legacy missing input is unknown");
        assertEquals("skipped", ps.effectiveCurved().status, "effectiveCurved falls back to sf");
    }

    private static void testDecoupledCurvedInputAndPartialFallback() {
        // 1. Phase 2 partial fallback: curved ABI drifted (failed), input stayed healthy (ok), sf="partial"
        String partialJson = "{"
                + "\"patcher_installed\":true,"
                + "\"active_slot\":\"_b\",\"inactive_slot\":\"_a\","
                + "\"active_has_ksu\":true,\"active_has_hid\":true,"
                + "\"patch_status\":{"
                + "  \"build_fp\":\"fp-dec-ota\","
                + "  \"sf\":{\"status\":\"partial\",\"reason\":\"curved ABI drift; input active\",\"stock_sha\":\"1111\",\"patched_sha\":\"2222\",\"build_fp\":\"fp-dec-ota\"},"
                + "  \"curved\":{\"status\":\"failed\",\"reason\":\"HighlightVisual+0x4ec mismatch\",\"stock_sha\":\"1111\",\"patched_sha\":\"\",\"build_fp\":\"fp-dec-ota\"},"
                + "  \"input\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"1111\",\"patched_sha\":\"2222\",\"build_fp\":\"fp-dec-ota\"},"
                + "  \"dpin\":{\"status\":\"cached\",\"reason\":\"\",\"stock_sha\":\"3333\",\"patched_sha\":\"4444\",\"build_fp\":\"fp-dec-ota\"},"
                + "  \"hz\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"5555\",\"patched_sha\":\"6666\",\"build_fp\":\"fp-dec-ota\"}"
                + "}"
                + "}";
        OtaStatus st = OtaState.parseOtaStatusJson(partialJson);
        assertTrue(st.patchStatus.sf.isPartial(), "sf.isPartial()");
        assertEquals(Health.YELLOW, st.patchStatus.sf.health(), "partial -> amber/YELLOW");
        assertTrue(st.patchStatus.sf.statusLabel().contains("部分激活"), "partial label");
        assertEquals(Health.RED, st.patchStatus.curved.health(), "curved failed -> RED");
        assertEquals("HighlightVisual+0x4ec mismatch", st.patchStatus.curved.reason, "curved fail reason");
        assertEquals(Health.GREEN, st.patchStatus.input.health(), "input ok -> GREEN");
        assertEquals(Health.GREEN, st.patchStatus.dpin.health(), "dpin cached -> GREEN");
        assertEquals(Health.GREEN, st.patchStatus.hz.health(), "hz ok -> GREEN");
        assertEquals(Health.RED, st.patchStatus.effectiveCurved().health(), "effectiveCurved uses curved");
        assertEquals(Health.GREEN, st.patchStatus.effectiveInput().health(), "effectiveInput uses input");

        // 2. Standalone single-plugin mode: curved enabled, input disabled
        String singlePlugin = "{"
                + "\"build_fp\":\"fp-single\","
                + "\"sf\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"aa\",\"patched_sha\":\"bb\"},"
                + "\"curved\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"aa\",\"patched_sha\":\"bb\"},"
                + "\"input\":{\"status\":\"disabled\",\"reason\":\"disabled in modules.conf\"},"
                + "\"dpin\":{\"status\":\"disabled\",\"reason\":\"module not installed\"},"
                + "\"hz\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"cc\",\"patched_sha\":\"dd\"}"
                + "}";
        PatchStatus ps2 = OtaState.parsePatchStatusJson(singlePlugin);
        assertFalse(ps2.sf.isPartial(), "not partial");
        assertEquals(Health.GREEN, ps2.curved.health(), "curved ok -> GREEN");
        assertEquals(Health.YELLOW, ps2.input.health(), "input disabled -> YELLOW");
        assertEquals("disabled in modules.conf", ps2.input.reason, "input disabled reason");

        // 3. Raw sf_patcher nested format fallback (curved/input nested inside sf object)
        String nestedSf = "{"
                + "\"build_fp\":\"fp-nested\","
                + "\"sf\":{\"status\":\"partial\",\"reason\":\"input drift\","
                + "  \"curved\":{\"status\":\"ok\",\"reason\":\"\"},"
                + "  \"input\":{\"status\":\"failed\",\"reason\":\"AxrifMouseSourceState+0x2c\"}"
                + "}"
                + "}";
        PatchStatus ps3 = OtaState.parsePatchStatusJson(nestedSf);
        assertTrue(ps3.sf.isPartial(), "nested sf partial");
        assertEquals(Health.GREEN, ps3.curved.health(), "nested curved ok");
        assertEquals(Health.RED, ps3.input.health(), "nested input failed");
        assertEquals("AxrifMouseSourceState+0x2c", ps3.input.reason, "nested input reason");
    }

    private static void testPrepareResponseParsing() {
        String okLine = "OTA_PREP_RES 1 {\"ok\":true,\"reason\":\"\",\"target_slot\":\"_a\","
                + "\"staged_build\":\"UXP4.261122.001.O5\",\"kmi\":\"6.1.162-android14-11\","
                + "\"backup_path\":\"/data/adb/aurahacks/backups/boot_a.img\","
                + "\"written_sha256\":\"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\"}";
        OtaPrepareResult r1 = OtaState.parsePrepareResponse(okLine);
        assertTrue(r1.ok, "prepare ok");
        assertEquals("_a", r1.targetSlot, "targetSlot");
        assertEquals("UXP4.261122.001.O5", r1.stagedBuild, "stagedBuild");
        assertEquals("/data/adb/aurahacks/backups/boot_a.img", r1.backupPath, "backupPath");
        assertEquals(64, r1.writtenSha256.length(), "writtenSha256 length");

        String failLine = "OTA_PREP_RES 0 {\"ok\":false,\"reason\":\"KMI mismatch: active=6.1.162 vs inactive=6.6.30\"}";
        OtaPrepareResult r2 = OtaState.parsePrepareResponse(failLine);
        assertFalse(r2.ok, "prepare failed");
        assertTrue(r2.reason.contains("KMI mismatch"), "fail reason");

        // Fail-closed if daemon returned 0 even when JSON says ok:true
        OtaPrepareResult r3 = OtaState.parsePrepareResponse("OTA_PREP_RES 0 {\"ok\":true}");
        assertFalse(r3.ok, "must fail closed when daemon flag is 0");

        OtaPrepareResult r4 = OtaState.parsePrepareResponse("OTA_PREP_RES 1 not-json");
        assertFalse(r4.ok, "invalid json fails closed");
    }

    private static void testGitHubReleaseJsonParsing() {
        String gh = "{"
                + "\"tag_name\":\"v4.0.0\","
                + "\"name\":\"AuraHacks v4.0.0 Self-Healing Suite\","
                + "\"published_at\":\"2026-12-14T10:00:00Z\","
                + "\"html_url\":\"https://github.com/JeffOwOSun/aurahacks/releases/tag/v4.0.0\","
                + "\"body\":\"- Self-healing SpaceFlinger v4\\n- OTA Root Guardian\\n\","
                + "\"assets\":["
                + "  {\"name\":\"AuraHacks-Suite-v4.zip\",\"size\":1234567,\"browser_download_url\":\"https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks-Suite-v4.zip\"},"
                + "  {\"name\":\"AuraHacks.apk\",\"size\":456789,\"browser_download_url\":\"https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/AuraHacks.apk\"},"
                + "  {\"name\":\"SHA256SUMS.txt\",\"size\":256,\"browser_download_url\":\"https://github.com/JeffOwOSun/aurahacks/releases/download/v4.0.0/SHA256SUMS.txt\"},"
                + "  {\"name\":\"evil.apk\",\"size\":10,\"browser_download_url\":\"http://insecure.example/evil.apk\"}"
                + "]"
                + "}";
        ReleaseInfo rel = OtaState.parseGitHubReleaseJson(gh);
        assertTrue(rel != null, "release parsed");
        assertEquals("v4.0.0", rel.tagName, "tagName");
        assertEquals("AuraHacks-Suite-v4.zip", rel.suiteZipName, "suiteZipName");
        assertEquals(1234567L, rel.suiteZipSize, "suiteZipSize");
        assertTrue(rel.hasSuiteZip(), "hasSuiteZip");
        assertEquals("AuraHacks.apk", rel.apkName, "apkName");
        assertEquals(456789L, rel.apkSize, "apkSize");
        assertTrue(rel.hasApk(), "hasApk");
        assertTrue(rel.shaSumsUrl.endsWith("/SHA256SUMS.txt"), "shaSumsUrl");
        assertTrue(rel.body.contains("\n"), "body newline decoded");

        // Reject non-HTTPS asset URLs
        String httpOnly = "{\"tag_name\":\"v4.0.1\",\"assets\":[{\"name\":\"AuraHacks.apk\",\"browser_download_url\":\"http://evil.com/AuraHacks.apk\"}]}";
        ReleaseInfo rel2 = OtaState.parseGitHubReleaseJson(httpOnly);
        assertTrue(rel2 != null, "parsed metadata");
        assertFalse(rel2.hasApk(), "non-HTTPS asset rejected");
    }

    private static void testSha256SumsAndVerify() {
        byte[] payload = "AuraHacks v4 test payload".getBytes(StandardCharsets.UTF_8);
        String actual = OtaState.sha256Hex(payload);
        assertEquals(64, actual.length(), "sha256 hex length");
        assertTrue(OtaState.verifySha256Hex(actual.toUpperCase(), actual), "case-insensitive verify");
        assertFalse(OtaState.verifySha256Hex("0000000000000000000000000000000000000000000000000000000000000000", actual), "mismatch rejected");
        assertFalse(OtaState.verifySha256Hex("short", actual), "short hash rejected");

        String sumsText = "# AuraHacks v4.0.0 checksums\n"
                + actual.toUpperCase() + "  build/AuraHacks-Suite-v4.zip\n"
                + "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789 *AuraHacks.apk\n"
                + "not-a-hash  ignored.bin\n";
        Map<String, String> map = OtaState.parseSha256Sums(sumsText);
        assertEquals(2, map.size(), "parsed 2 valid entries");
        assertEquals(actual, map.get("AuraHacks-Suite-v4.zip"), "basename stripped and lowercased");
        assertEquals("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789", map.get("AuraHacks.apk"), "star prefix stripped");
    }

    private static void testVersionComparisons() {
        assertTrue(OtaState.isNewerVersion("v4.0.0", "3.1"), "v4.0.0 > 3.1");
        assertTrue(OtaState.isNewerVersion("v4.0.1", "4.0.0"), "v4.0.1 > 4.0.0");
        assertTrue(OtaState.isNewerVersion("v4.10.0", "v4.2.9"), "numeric compare 10 > 2");
        assertTrue(OtaState.isNewerVersion("v4.0.0", "v4.0.0-rc1"), "release > prerelease");
        assertFalse(OtaState.isNewerVersion("v4.0.0", "4.0.0"), "same version not newer");
        assertFalse(OtaState.isNewerVersion("v3.1", "4.0.0"), "older version not newer");
    }

    private static void testSelfUpdatePathSecurity() {
        String okZip = "/data/user/0/com.xreal.aurahacks/cache/aurahacks_upd_suite.zip";
        String okApk = "/data/local/tmp/aurahacks_upd_app.apk";
        assertTrue(OtaState.isSafeSelfUpdatePath(okZip, ".zip"), "valid cache zip");
        assertTrue(OtaState.isSafeSelfUpdatePath(okApk, ".apk"), "valid tmp apk");
        assertEquals("SELF_UPDATE " + okZip + " " + okApk, OtaState.buildSelfUpdateCmd(okZip, okApk), "both cmd");
        assertEquals("SELF_UPDATE " + okZip + " -", OtaState.buildSelfUpdateCmd(okZip, null), "zip only cmd");
        assertEquals("SELF_UPDATE - " + okApk, OtaState.buildSelfUpdateCmd("", okApk), "apk only cmd");

        // Legacy /data/data normalization
        assertEquals("SELF_UPDATE " + okZip + " -",
                OtaState.buildSelfUpdateCmd("/data/data/com.xreal.aurahacks/cache/aurahacks_upd_suite.zip", null),
                "normalize /data/data");

        // Security rejections
        assertEquals(null, OtaState.buildSelfUpdateCmd(null, null), "reject both null");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/aurahacks_upd_../evil.zip", ".zip"), "reject ..");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/user/0/com.xreal.aurahacks/cache/a//b.zip", ".zip"), "reject //");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/aurahacks_upd_a;id.zip", ".zip"), "reject semicolon");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/aurahacks_upd_$(id).zip", ".zip"), "reject command sub");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/aurahacks_upd_a b.zip", ".zip"), "reject space");
        assertFalse(OtaState.isSafeSelfUpdatePath("/sdcard/Download/AuraHacks.apk", ".apk"), "reject wrong prefix");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/other.zip", ".zip"), "reject tmp without prefix");
        assertFalse(OtaState.isSafeSelfUpdatePath("/data/local/tmp/aurahacks_upd_foo.sh", ".zip"), "reject wrong ext");
    }
}
