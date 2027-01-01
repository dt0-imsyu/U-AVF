// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.util.Locale;
import java.util.Set;

/**
 * Pure JDK 17 high-level readiness matrix computed from local compatibility checks.
 * Summarizes whether Ubuntu, Windows, MaliBridge GPU acceleration, software rendering,
 * and multicore are expected to work on this device without bundling heavy OS images.
 */
public record ReadinessSummary(
        String ubuntuVerdict,
        String windowsVerdict,
        String gpuAccelVerdict,
        String softRenderVerdict,
        boolean multicoreReady,
        String memoryStatus) {

    public static final Set<String> UBUNTU_VERDICTS = Set.of(
            "ready_multicore", "ready_single_cpu", "api_only", "unavailable", "not_tested");
    public static final Set<String> WINDOWS_VERDICTS = Set.of(
            "likely_ready", "api_only", "limited_single_cpu", "unavailable", "not_tested");
    public static final Set<String> GPU_VERDICTS = Set.of(
            "malibridge_ready", "vulkan_only", "software_only", "unavailable", "not_tested");
    public static final Set<String> SOFT_VERDICTS = Set.of(
            "llvmpipe_ready", "softpipe_only", "unavailable", "not_tested");

    private static final long MIN_SAFE_HOST_RAM_BYTES = 7L << 30; // ~8 GB class device

    /** Computes verdicts directly from the 32-element CompatibilityChecks results array. */
    public static ReadinessSummary fromChecks(String[] checks, long hostRamBytes, boolean multicoreCapable) {
        if (checks == null || checks.length < 32) {
            return new ReadinessSummary("not_tested", "not_tested", "not_tested", "not_tested", false, "unknown");
        }
        String memStatus = hostRamBytes <= 0 ? "unknown"
                : (hostRamBytes >= MIN_SAFE_HOST_RAM_BYTES ? "ok" : "lmkd_risk");

        boolean arm64Fail = isFail(checks[0]);
        boolean avfFail = isFail(checks[1]) || isFail(checks[26]);
        boolean permFail = isFail(checks[2]);
        boolean avfPass = isPass(checks[1]) && isPass(checks[26]);
        boolean vmCorePass = isPass(checks[4]) && isPass(checks[5]) && isPass(checks[6]) && isPass(checks[8]);
        boolean vmCoreFail = isFail(checks[4]) || isFail(checks[5]) || isFail(checks[6])
                || isFail(checks[8]) || isFail(checks[10]);

        boolean winPass = isPass(checks[25]);
        boolean winFail = isFail(checks[25]);
        boolean winHasSmp = winPass && !safeLower(checks[25]).contains("single-cpu");
        boolean multicore = multicoreCapable && (winHasSmp || (isPass(checks[16]) && vmCorePass));

        // 1. Ubuntu verdict
        String ubuntu;
        if (arm64Fail || avfFail || permFail) {
            ubuntu = "unavailable";
        } else if (vmCorePass) {
            ubuntu = multicore ? "ready_multicore" : "ready_single_cpu";
        } else if (vmCoreFail && !isUiOnlyAssetFailure(checks[3])) {
            ubuntu = "unavailable";
        } else if (avfPass) {
            ubuntu = "api_only";
        } else {
            ubuntu = "not_tested";
        }

        // 2. Windows verdict
        String windows;
        if (arm64Fail || avfFail || permFail || winFail) {
            windows = "unavailable";
        } else if (winPass) {
            if (vmCorePass) {
                windows = winHasSmp ? "likely_ready" : "limited_single_cpu";
            } else if (vmCoreFail && !isUiOnlyAssetFailure(checks[3])) {
                windows = "unavailable";
            } else {
                windows = "api_only";
            }
        } else {
            windows = "not_tested";
        }

        // 3. Soft render verdict (llvmpipe / softpipe)
        boolean llvmPass = isPass(checks[29]);
        boolean llvmFail = isFail(checks[29]);
        boolean softPass = isPass(checks[31]);
        boolean softFail = isFail(checks[31]);
        String softRender;
        if (llvmPass) {
            softRender = "llvmpipe_ready";
        } else if (softPass) {
            softRender = "softpipe_only";
        } else if (llvmFail && softFail) {
            softRender = "unavailable";
        } else if (llvmFail) {
            softRender = "unavailable";
        } else {
            softRender = "not_tested";
        }

        // 4. GPU acceleration verdict (MaliBridge)
        boolean mbPass = isPass(checks[24]);
        boolean mbFail = isFail(checks[24]);
        String gpuAccel;
        if (mbPass) {
            gpuAccel = safeLower(checks[24]).contains("not bundled") ? "vulkan_only" : "malibridge_ready";
        } else if (mbFail) {
            gpuAccel = (llvmPass || softPass) ? "software_only" : "unavailable";
        } else {
            gpuAccel = "not_tested";
        }

        return new ReadinessSummary(ubuntu, windows, gpuAccel, softRender, multicore, memStatus);
    }

    private static boolean isUiOnlyAssetFailure(String check3) {
        String lower = safeLower(check3);
        return lower.contains("ui-only") || lower.contains("not bundled")
                || lower.contains("probe image missing") || lower.contains("filenotfound");
    }

    private static boolean isPass(String raw) {
        return raw != null && (raw.startsWith("Passed") || raw.startsWith("PASS"));
    }

    private static boolean isFail(String raw) {
        return raw != null && (raw.startsWith("Failed") || raw.startsWith("FAIL")
                || raw.startsWith("TIMEOUT") || raw.startsWith("UNSUPPORTED"));
    }

    private static String safeLower(String raw) {
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT);
    }
}
