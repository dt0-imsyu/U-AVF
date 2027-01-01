// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.util.Locale;
import java.util.Set;

/**
 * Pure JDK 17 high-level readiness matrix computed from local compatibility checks.
 * Combines real VM probe evidence (including Windows SMP+ACPI boot) and the 4-stage
 * Vulkan/AHB GPU probe into clean, honest verdicts for both the UI and Firebase v4.
 */
public record ReadinessSummary(
        String ubuntuVerdict,
        String windowsVerdict,
        String gpuAccelVerdict,
        String softRenderVerdict,
        boolean multicoreReady,
        String memoryStatus,
        String gpuVendor,
        String gpuDriverVersion,
        String gpuFailStage,
        int windowsSmpCpus,
        String windowsAcpiTables) {

    public ReadinessSummary(
            String ubuntuVerdict,
            String windowsVerdict,
            String gpuAccelVerdict,
            String softRenderVerdict,
            boolean multicoreReady,
            String memoryStatus) {
        this(ubuntuVerdict, windowsVerdict, gpuAccelVerdict, softRenderVerdict,
                multicoreReady, memoryStatus, "unknown", "", "not_tested", 0, "");
    }

    public static final Set<String> UBUNTU_VERDICTS = Set.of(
            "ready_multicore", "ready_single_cpu", "api_only", "unavailable", "not_tested");
    public static final Set<String> WINDOWS_VERDICTS = Set.of(
            "ready_smp_acpi", "likely_ready", "api_only", "limited_single_cpu", "unavailable", "not_tested");
    public static final Set<String> GPU_VERDICTS = Set.of(
            "malibridge_ready", "experimental_non_mali", "limited", "vulkan_only", "software_only", "unavailable", "not_tested");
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

        String winRaw = checks[25] == null ? "" : checks[25];
        boolean winPass = isPass(winRaw);
        boolean winFail = isFail(winRaw);
        int winSmpCpus = WindowsProbeEvidence.parseSmpCpus(winRaw);
        String winAcpi = WindowsProbeEvidence.parseAcpiTables(winRaw);
        boolean winRealSmpVerified = winPass && (winRaw.contains("WINDOWS_SMP_ACPI_VERIFIED") || winSmpCpus >= 2);
        boolean winSingleCpuOnly = safeLower(winRaw).contains("single_cpu") || safeLower(winRaw).contains("single-cpu");
        boolean multicore = multicoreCapable && (winRealSmpVerified || (winPass && !winSingleCpuOnly) || (isPass(checks[16]) && vmCorePass));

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

        // 2. Windows verdict (honest: requires real SMP+ACPI+4GB+vsock VM proof for ready_smp_acpi)
        String windows;
        if (arm64Fail || avfFail || permFail) {
            windows = "unavailable";
        } else if (winRealSmpVerified && vmCorePass) {
            windows = "ready_smp_acpi";
        } else if (winSingleCpuOnly && vmCorePass) {
            windows = "limited_single_cpu";
        } else if (winFail) {
            windows = "unavailable";
        } else if (winPass) {
            if (vmCorePass) {
                windows = winSingleCpuOnly ? "limited_single_cpu" : "likely_ready";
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

        // 4. GPU acceleration verdict (4-stage Vulkan + AHB + vendor check)
        String mbRaw = checks[24] == null ? "" : checks[24];
        GpuProbeReport gpu = GpuProbeReport.parse(mbRaw);
        boolean mbPass = isPass(mbRaw);
        boolean mbFail = isFail(mbRaw);
        String gpuAccel;
        if (mbRaw.contains("verdict=")) {
            gpuAccel = gpu.firebaseVerdict();
        } else if (mbPass) {
            gpuAccel = safeLower(mbRaw).contains("not bundled") ? "vulkan_only" : gpu.firebaseVerdict();
        } else if (mbFail) {
            gpuAccel = (llvmPass || softPass) ? "software_only" : "unavailable";
        } else {
            gpuAccel = "not_tested";
        }

        return new ReadinessSummary(
                ubuntu, windows, gpuAccel, softRender, multicore, memStatus,
                gpu.vendor(), gpu.driverVersion(), gpu.failStage(), winSmpCpus, winAcpi);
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
