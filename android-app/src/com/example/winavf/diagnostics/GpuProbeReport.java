// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure JDK 17 structured representation of the 4-stage GPU acceleration probe.
 * Parses key=value pipe strings produced by libuavf_gpu_probe.so (or legacy libmavk_runtime_probe.so)
 * so both the Compose UI ("Readiness Summary" + "Technical details") and Firebase v4 snapshots
 * share one consistent, honest classification across Mali, Adreno, PowerVR, Xclipse, and other GPUs.
 */
public record GpuProbeReport(
        String verdict,        // ready | experimental | limited | unsupported | not_tested
        String failStage,      // none | stage1_gpu | stage2_vulkan_contract | stage2_optional_ext | stage3_ahb_path | not_tested
        String stage1,         // PASS | FAIL | NOT_TESTED
        String stage2,         // PASS | WARN | FAIL | NOT_TESTED
        String stage3,         // PASS | FAIL | NOT_TESTED
        String vendor,         // mali | adreno | powervr | xclipse | other | unknown
        String gpuName,
        String vulkanApi,
        String driverVersion,
        String missingCore,
        String missingOpt,
        String detail) {

    public static GpuProbeReport notTested() {
        return new GpuProbeReport("not_tested", "not_tested", "NOT_TESTED", "NOT_TESTED", "NOT_TESTED",
                "unknown", "unknown", "", "", "none", "none", "");
    }

    /** Parses either the new 4-stage probe format or the legacy PASS|gpu=... format. */
    public static GpuProbeReport parse(String raw) {
        if (raw == null || raw.isBlank()) return notTested();
        String trimmed = raw.trim();
        // Strip leading "Passed · " or "PASS · CODE · " prefixes before key=value fields
        String body = trimmed;
        int firstEq = body.indexOf('=');
        if (firstEq > 0) {
            int lastDot = body.lastIndexOf("· ", firstEq);
            if (lastDot >= 0) {
                body = body.substring(lastDot + 2).trim();
            }
        }
        boolean legacyPass = body.startsWith("PASS|");
        if (legacyPass) body = body.substring(5);
        else if (body.startsWith("UNSUPPORTED|")) body = body.substring(12);

        Map<String, String> kv = new LinkedHashMap<>();
        for (String part : body.split("\\|")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                kv.put(part.substring(0, eq).trim().toLowerCase(Locale.ROOT), part.substring(eq + 1).trim());
            }
        }
        if (kv.isEmpty()) {
            return new GpuProbeReport("unsupported", "stage1_gpu", "FAIL", "NOT_TESTED", "NOT_TESTED",
                    "unknown", "unknown", "", "", "none", "none", trimmed);
        }

        String gpu = kv.getOrDefault("gpu", kv.getOrDefault("device", "unknown"));
        String vendor = kv.getOrDefault("vendor", "");
        if (vendor.isEmpty() || vendor.startsWith("0x")) {
            vendor = classifyVendor(vendor, gpu);
        }
        String vk = kv.getOrDefault("vk", kv.getOrDefault("api", ""));
        String driver = kv.getOrDefault("driver", "");
        String detail = kv.getOrDefault("detail", kv.getOrDefault("reason", ""));

        if (kv.containsKey("verdict")) {
            String verdict = normalizeVerdict(kv.get("verdict"));
            String failStage = normalizeFailStage(kv.getOrDefault("fail_stage", "none"));
            return new GpuProbeReport(
                    verdict,
                    failStage,
                    kv.getOrDefault("s1", "NOT_TESTED"),
                    kv.getOrDefault("s2", "NOT_TESTED"),
                    kv.getOrDefault("s3", "NOT_TESTED"),
                    vendor,
                    gpu,
                    vk,
                    driver,
                    kv.getOrDefault("missing_core", "none"),
                    kv.getOrDefault("missing_opt", "none"),
                    detail);
        }

        // Legacy Mavk probe fallback (PASS|gpu=...|vendor=0x13b5|api=...|ahb=1|foreign=1|syncfd=1)
        if (legacyPass || "1".equals(kv.get("ahb"))) {
            boolean coreOk = "1".equals(kv.get("ahb")) && "1".equals(kv.get("syncfd")) && "1".equals(kv.get("foreign"));
            if (coreOk) {
                String v = "mali".equals(vendor) ? "ready" : "experimental";
                return new GpuProbeReport(v, "none", "PASS", "PASS", "PASS",
                        vendor, gpu, vk, driver, "none", "none", "legacy_mavk_probe");
            }
        }
        return new GpuProbeReport("unsupported", "stage1_gpu", "FAIL", "NOT_TESTED", "NOT_TESTED",
                vendor, gpu, vk, driver, "none", "none", detail);
    }

    public String firebaseVerdict() {
        return switch (verdict) {
            case "ready" -> "malibridge_ready";
            case "experimental" -> "experimental_non_mali";
            case "limited" -> "limited";
            case "unsupported" -> "unavailable";
            default -> "not_tested";
        };
    }

    public String vendorDisplayName() {
        return switch (vendor) {
            case "mali" -> "ARM Mali / Immortalis";
            case "adreno" -> "Qualcomm Adreno";
            case "powervr" -> "Imagination PowerVR";
            case "xclipse" -> "Samsung Xclipse";
            case "other" -> "Other GPU";
            default -> "Unknown";
        };
    }

    public static String classifyVendor(String vendorHex, String gpuName) {
        String lowHex = vendorHex == null ? "" : vendorHex.toLowerCase(Locale.ROOT);
        String lowGpu = gpuName == null ? "" : gpuName.toLowerCase(Locale.ROOT);
        if (lowHex.equals("0x13b5") || lowGpu.contains("mali") || lowGpu.contains("immortalis")) return "mali";
        if (lowHex.equals("0x5143") || lowGpu.contains("adreno")) return "adreno";
        if (lowHex.equals("0x1010") || lowGpu.contains("powervr")) return "powervr";
        if (lowHex.equals("0x144d") || lowHex.equals("0x1002") || lowGpu.contains("xclipse") || lowGpu.contains("radeon")) return "xclipse";
        return lowGpu.isEmpty() || lowGpu.equals("unknown") ? "unknown" : "other";
    }

    private static String normalizeVerdict(String raw) {
        if (raw == null) return "unsupported";
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "ready", "experimental", "limited", "unsupported", "not_tested" -> raw.trim().toLowerCase(Locale.ROOT);
            default -> "unsupported";
        };
    }

    private static String normalizeFailStage(String raw) {
        if (raw == null || raw.isBlank()) return "none";
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "none", "stage1_gpu", "stage2_vulkan_contract", "stage2_optional_ext", "stage3_ahb_path", "not_tested" ->
                    raw.trim().toLowerCase(Locale.ROOT);
            default -> "stage1_gpu";
        };
    }
}
