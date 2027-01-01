// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure JDK 17 builder for indexed Firebase diagnostic documents (schemaVersion 4).
 * Classifies real U-AVF/OpenAVF failure modes, normalizes error signatures for
 * automatic clustering, and compacts/sanitizes log tails within Firestore Spark limits.
 */
public final class DiagnosticReportBuilder {
    public static final int SCHEMA_VERSION = 4;
    public static final int MAX_REPORT_LOG_BYTES = 64 * 1024;
    public static final int MAX_SNAPSHOT_LOG_BYTES = 16 * 1024;

    public static final Set<String> GUEST_OS_VALUES = Set.of("windows", "ubuntu", "none");
    public static final Set<String> GRAPHICS_PROFILES = Set.of(
            "llvmpipe", "softpipe", "virgl", "mavk", "h264", "raw", "none", "unknown");
    public static final Set<String> STAGES = Set.of(
            "avf_init", "avf_permissions", "vm_create", "vm_start", "uefi_boot",
            "guest_boot", "multicore_boot", "display_connect", "display_ready",
            "ubuntu_white_screen", "windows_boot", "windows_setup", "runtime_crash",
            "lmkd_kill", "gpu_fault", "mavk_crash", "shutdown_hang", "all_passed");

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern KD_STATUS = Pattern.compile("\\bstatus\\s+0x([a-fA-F0-9]{8})\\b");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{12,}");
    private static final Pattern API_KEY = Pattern.compile("\\bAIza[0-9A-Za-z_-]{20,}\\b");
    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b");
    private static final Pattern EMAIL = Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern ANDROID_DATA_PATH = Pattern.compile("/(?:data/user/\\d+|storage/emulated/\\d+|sdcard)/[^\\s'\";,)]+");
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    public record DeviceInfo(
            String deviceModel,
            String manufacturer,
            String soc,
            String gpuRenderer,
            int androidApi,
            int totalRamGb) {
        public DeviceInfo {
            deviceModel = boundedClean(deviceModel, 64, "unknown");
            manufacturer = boundedClean(manufacturer, 48, "unknown");
            soc = boundedClean(soc, 96, "unknown");
            gpuRenderer = boundedClean(gpuRenderer, 96, "unknown");
            androidApi = Math.max(31, Math.min(100, androidApi));
            totalRamGb = Math.max(0, Math.min(512, totalRamGb));
        }
    }

    public record Classification(String stage, String errorCode, String errorSignature) {}

    public record CompactLog(String text, int utf8Bytes, boolean truncated) {}

    public record RuntimeReport(
            String reportId,
            String appVersion,
            int versionCode,
            String guestOs,
            String graphicsProfile,
            int vcpuCount,
            int vmRamMb,
            String stage,
            String errorCode,
            String errorSignature,
            DeviceInfo device,
            String exitReason,
            String logTail,
            int logBytes,
            boolean logTruncated) {
        public boolean multicore() { return vcpuCount > 1; }
    }

    public record AvfSnapshotRecord(
            String snapshotId,
            String appVersion,
            int versionCode,
            String guestOs,
            String graphicsProfile,
            int vcpuCount,
            int vmRamMb,
            boolean avfPassed,
            String status,
            String stage,
            String errorCode,
            String errorSignature,
            DeviceInfo device,
            String avfModuleVersion,
            String avfSnapshotHash,
            String ubuntuVerdict,
            String windowsVerdict,
            String gpuAccelVerdict,
            String softRenderVerdict,
            boolean multicoreReady,
            String gpuVendor,
            String gpuDriverVersion,
            String gpuFailStage,
            int windowsSmpCpus,
            String windowsAcpiTables,
            String logTail,
            int logBytes,
            boolean logTruncated) {}

    private DiagnosticReportBuilder() {}

    public static String normalizeGuestOs(String raw) {
        if (raw == null) return "none";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("win")) return "windows";
        if (lower.contains("ubuntu") || lower.contains("linux")) return "ubuntu";
        return "none";
    }

    public static String normalizeGraphicsProfile(String raw) {
        if (raw == null || raw.isBlank()) return "unknown";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("mavk") || lower.contains("malibridge")) return "mavk";
        if (lower.contains("virgl")) return "virgl";
        if (lower.contains("softpipe")) return "softpipe";
        if (lower.contains("llvmpipe") || lower.contains("software")) return "llvmpipe";
        if (lower.contains("h264") || lower.contains("encoded")) return "h264";
        if (lower.contains("raw") || lower.contains("rfb") || lower.contains("vnc")) return "raw";
        if (lower.equals("none")) return "none";
        return "unknown";
    }

    /**
     * Classifies a runtime failure into a stable indexed (stage, errorCode, errorSignature) triple.
     */
    public static Classification classifyRuntimeFailure(
            String guestOsRaw,
            String graphicsProfileRaw,
            int vcpuCount,
            String operationRaw,
            String detailRaw,
            String exitReasonRaw,
            String consoleTailRaw,
            String mavkTailRaw,
            Set<String> observedEvents) {
        String guestOs = normalizeGuestOs(guestOsRaw);
        String graphics = normalizeGraphicsProfile(graphicsProfileRaw);
        String op = safeLower(operationRaw);
        String detail = safeLower(detailRaw);
        String exit = safeLower(exitReasonRaw);
        String console = safeLower(consoleTailRaw);
        String mavk = safeLower(mavkTailRaw);
        String combined = detail + "\n" + exit + "\n" + mavk + "\n" + console;
        Set<String> events = observedEvents == null ? Set.of() : observedEvents;

        String stage;
        String code;

        // 1. Process killed by LMKD / low memory
        if (exit.contains("reason_low_memory") || exit.contains("lmkd") || detail.contains("lmkd")
                || detail.contains("low_memory") || detail.contains("out of memory")) {
            stage = "lmkd_kill";
            code = (exit.contains(":mavk") || detail.contains(":mavk"))
                    ? "LMKD_MAVK_KILL" : "LMKD_LOW_MEMORY";
        }
        // 2. :mavk GPU bridge native crash or Vulkan fault
        else if (exit.contains(":mavk") && (exit.contains("crash") || exit.contains("sig"))) {
            stage = "mavk_crash";
            code = "MAVK_PROCESS_CRASH";
        } else if (containsAny(detail + "\n" + mavk, "mavk_mesa_connect_fail", "libmavk_runtime_probe",
                "mavk renderer", "mavk display", "mavk_exit=", "mavk disconnected")) {
            stage = "mavk_crash";
            if (combined.contains("vk_error_device_lost")) code = "MAVK_VK_DEVICE_LOST";
            else if (combined.contains("mavk_mesa_connect_fail")) code = "MAVK_MESA_CONNECT_FAIL";
            else if (combined.contains("sigsegv") || combined.contains("sigabrt")) code = "MAVK_NATIVE_SIGNAL";
            else code = "MAVK_BRIDGE_FAILURE";
        }
        // 3. GPU / VirGL / llvmpipe / shader / EGL fault
        else if (containsAny(combined, "invalid rutabaga", "virglrenderer", "vk_error_device_lost",
                "eglcreatecontext", "gpu worker thread", "sigill")) {
            stage = "gpu_fault";
            if (combined.contains("rutabaga") || combined.contains("virglrenderer")) code = "VIRGL_RUTABAGA_FAIL";
            else if (combined.contains("sigill")) code = "SOFTWARE_RENDERER_SIGILL";
            else if (combined.contains("vk_error_device_lost")) code = "VULKAN_DEVICE_LOST";
            else code = "GPU_RENDERER_FAULT";
        }
        // 4. AVF permissions missing
        else if (containsAny(detail, "manage_virtual_machine", "use_custom_virtual_machine",
                "permission_denied", "permission required", "securityexception")) {
            stage = "avf_permissions";
            code = "AVF_PERMISSION_DENIED";
        }
        // 5. Ubuntu white screen / blank frame / X11/Wayland compositor failure
        else if ("ubuntu".equals(guestOs) && (containsAny(combined, "white screen", "белый экран",
                "blank screen", "black screen", "capture_session_unavailable", "xorg", "xvnc",
                "wayland", "mutter", "gnome-shell")
                || (("display_reconnect".equals(op) || containsAny(detail, "display", "frame", "vsock", "4055", "4057"))
                && (events.contains("GDM started") || events.contains("systemd userspace")
                || events.contains("Ubuntu session starting"))))) {
            stage = "ubuntu_white_screen";
            if (combined.contains("capture_session_unavailable")) code = "UBUNTU_X11_CAPTURE_UNAVAILABLE";
            else if (combined.contains("wayland")) code = "UBUNTU_WAYLAND_COMPOSITOR_FAIL";
            else if (combined.contains("white screen") || combined.contains("белый экран")) code = "UBUNTU_WHITE_SCREEN";
            else if (combined.contains("gnome-shell") || combined.contains("mutter")) code = "UBUNTU_GNOME_SHELL_FAIL";
            else code = "UBUNTU_DISPLAY_BLANK_OR_TIMEOUT";
        }
        // 6. Explicit Windows KD memory crash before generic multicore heuristics
        else if ("windows".equals(guestOs) && KD_STATUS.matcher(detailRaw == null ? "" : detailRaw).find()) {
            Matcher kd = KD_STATUS.matcher(detailRaw == null ? "" : detailRaw);
            kd.find();
            stage = "windows_boot";
            code = "KD_STATUS_" + kd.group(1).toUpperCase(Locale.ROOT);
        }
        // 7. Multicore boot failure / SMP hang (vcpuCount > 1)
        else if (vcpuCount > 1 && (containsAny(combined, "smp bringup", "smp hang", "smp timeout",
                "multicore", "secondary cpu", "rcu_sched", "soft lockup", "watchdog",
                "cpu_topology_match_host", "bringing up secondary")
                || (!events.contains("Desktop presented") && !events.contains("GDM started")
                && !events.contains("Windows setup frame")
                && containsAny(detail, "timeout", "hang", "stalled", "unresponsive", "crosvm")))) {
            stage = "multicore_boot";
            if (combined.contains("rcu") || combined.contains("soft lockup") || combined.contains("watchdog")) {
                code = "MULTICORE_KERNEL_STALL";
            } else if (combined.contains("cpu_topology")) {
                code = "MULTICORE_TOPOLOGY_REJECTED";
            } else if (combined.contains("crosvm")) {
                code = "MULTICORE_CROSVM_CRASH";
            } else {
                code = "MULTICORE_BOOT_HANG";
            }
        }
        // 8. Shutdown / reboot hang
        else if ("shutdown".equals(op) || "reboot".equals(op)) {
            stage = "shutdown_hang";
            code = "reboot".equals(op) ? "VM_REBOOT_FAIL" : "VM_SHUTDOWN_HANG";
        }
        // 9. UEFI / EDK2 boot abort (check before generic disk/image errors so StartImage matches UEFI)
        else if (containsAny(combined, "efi_aborted", "bootaa64.efi", "edk ii", "uefi")) {
            stage = "uefi_boot";
            code = combined.contains("efi_aborted") ? "UEFI_START_IMAGE_ABORTED" : "UEFI_BOOT_FAIL";
        }
        // 10. AVF / crosvm / VM create / disk errors
        else if (containsAny(detail, "hidden_api_blocked", "hidden_api_policy")) {
            stage = "avf_init";
            code = "HIDDEN_API_BLOCKED";
        } else if (containsAny(detail, "virtualmachinemanager", "avf_api_unavailable",
                "signature_mismatch", "missing_method", "missing_class")) {
            stage = "avf_init";
            code = "AVF_API_INCOMPATIBLE";
        } else if (containsAny(detail, "crosvm", "virtualmachineexception", "createvm", "vm_create")) {
            stage = "vm_create";
            code = detail.contains("crosvm") ? "CROSVM_ABORT" : "AVF_VM_CREATE_FAIL";
        } else if (containsAny(detail, "disk", "gpt", "esp", "disk image", "raw image", "udf", "iso")) {
            stage = "vm_start";
            code = "VM_STORAGE_OR_DISK_FAIL";
        }
        // 11. Windows-specific failures
        else if ("windows".equals(guestOs)) {
            if (containsAny(combined, "winpe", "dism", "install.wim", "install.swm", "wimlib", "setup")) {
                stage = "windows_setup";
                code = "WINDOWS_SETUP_FAIL";
            } else if (containsAny(detail, "display", "vsock", "4055", "frame")) {
                stage = "display_connect";
                code = "WINDOWS_DISPLAY_CONNECT_FAIL";
            } else {
                stage = "windows_boot";
                code = "WINDOWS_BOOT_FAIL";
            }
        }
        // 11. Display connection / reconnect failure
        else if ("display_reconnect".equals(op) || containsAny(detail, "display", "vsock", "frame", "h264", "rfb")) {
            stage = "display_connect";
            code = "DISPLAY_TRANSPORT_FAIL";
        }
        // 12. Generic guest boot vs runtime crash
        else if ("boot".equals(op) && !events.contains("Desktop presented")) {
            stage = "guest_boot";
            code = "GUEST_BOOT_FAIL";
        } else {
            stage = "runtime_crash";
            code = "RUNTIME_FAILURE";
        }

        String signature = buildErrorSignature(guestOs, stage, code, graphics, vcpuCount);
        return new Classification(stage, boundedCode(code), signature);
    }

    /** Classifies a compatibility probe (`avf_snapshots`) into top-level indexed stage/signature. */
    public static Classification classifyAvfSnapshot(
            String statusRaw,
            String firstFailingStageRaw,
            String firstFailureCodeRaw,
            String graphicsProfileRaw,
            int vcpuCount) {
        String status = statusRaw == null ? "INSUFFICIENT_DATA" : statusRaw.trim().toUpperCase(Locale.ROOT);
        String rawStage = safeLower(firstFailingStageRaw);
        String rawCode = firstFailureCodeRaw == null ? "" : firstFailureCodeRaw.trim().toUpperCase(Locale.ROOT);
        String graphics = normalizeGraphicsProfile(graphicsProfileRaw);

        if ("COMPATIBLE".equals(status) && rawStage.isEmpty()) {
            return new Classification("all_passed", "OK", "none:all_passed:ok");
        }
        String stage = mapDiagnosticStage(rawStage, vcpuCount);
        String code = rawCode.isEmpty() ? ("COMPATIBLE".equals(status) ? "OK" : "PROBE_STAGE_FAIL") : boundedCode(rawCode);
        String sig = buildErrorSignature("none", stage, code, graphics, vcpuCount);
        return new Classification(stage, code, sig);
    }

    static String mapDiagnosticStage(String rawStage, int vcpuCount) {
        if (rawStage == null || rawStage.isEmpty()) return "avf_init";
        return switch (rawStage) {
            case "android_avf", "host" -> "avf_init";
            case "vm_create", "create" -> "vm_create";
            case "cpu" -> vcpuCount > 1 ? "multicore_boot" : "vm_start";
            case "memory", "storage", "virtio_block", "pci", "fdt" -> "vm_start";
            case "uboot", "uefi", "gpt_esp", "efi_loader" -> "uefi_boot";
            case "linux_kernel", "linux_userspace", "boot", "vsock" -> "guest_boot";
            case "windows_boot" -> "windows_boot";
            case "mavk" -> "mavk_crash";
            case "virgl", "llvmpipe", "softpipe", "gpu" -> "gpu_fault";
            case "virtual_display", "software_desktop", "h264_transport" -> "display_ready";
            case "shutdown", "restart", "lifecycle_recovery" -> "shutdown_hang";
            default -> STAGES.contains(rawStage) ? rawStage : "avf_init";
        };
    }

    public static String buildErrorSignature(
            String guestOs, String stage, String errorCode, String graphicsProfile, int vcpuCount) {
        String os = normalizeGuestOs(guestOs);
        String st = STAGES.contains(stage) ? stage : "runtime_crash";
        String cd = boundedCode(errorCode).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        sb.append(os).append(':').append(st).append(':').append(cd);
        if ("ubuntu_white_screen".equals(st) || "gpu_fault".equals(st)
                || "mavk_crash".equals(st) || "display_connect".equals(st)) {
            sb.append(':').append(normalizeGraphicsProfile(graphicsProfile));
        } else if ("multicore_boot".equals(st) && vcpuCount > 1) {
            sb.append(":vcpu").append(Math.min(vcpuCount, 128));
        }
        String sig = sb.toString();
        return sig.length() <= 160 ? sig : sig.substring(0, 160);
    }

    /**
     * Builds a sanitized, structured log bundle strictly bounded to <= maxBytes UTF-8.
     * Keeps the tail of each section so the actual failure context survives truncation.
     */
    public static CompactLog compactLogs(Map<String, String> sections, int maxBytes) {
        int limit = Math.max(256, Math.min(maxBytes, MAX_REPORT_LOG_BYTES));
        if (sections == null || sections.isEmpty()) {
            return new CompactLog("", 0, false);
        }

        // Preserve insertion order, clean & deduplicate each section first.
        LinkedHashMap<String, String> cleaned = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : sections.entrySet()) {
            String key = boundedClean(entry.getKey(), 32, "log");
            String body = sanitizeLogText(entry.getValue());
            if (!body.isEmpty()) cleaned.put(key, body);
        }
        if (cleaned.isEmpty()) return new CompactLog("", 0, false);

        // First try full assembly; if within limit, return untouched.
        String full = renderSections(cleaned);
        byte[] fullBytes = full.getBytes(StandardCharsets.UTF_8);
        if (fullBytes.length <= limit) {
            return new CompactLog(full, fullBytes.length, false);
        }

        // Otherwise allocate per-section budgets prioritizing small high-signal headers first,
        // and keeping the TAIL of large console/crosvm/mavk logs.
        int overheadPerSection = 32;
        int remainingBudget = Math.max(128, limit - cleaned.size() * overheadPerSection - 40);
        int perSectionFair = Math.max(128, remainingBudget / cleaned.size());

        LinkedHashMap<String, String> fitted = new LinkedHashMap<>();
        int used = 0;
        int largeCount = 0;
        for (String val : cleaned.values()) {
            int len = val.getBytes(StandardCharsets.UTF_8).length;
            if (len <= perSectionFair) used += len;
            else largeCount++;
        }
        int largeBudget = largeCount == 0
                ? perSectionFair
                : Math.max(128, (remainingBudget - used) / largeCount);

        for (Map.Entry<String, String> entry : cleaned.entrySet()) {
            String val = entry.getValue();
            int len = val.getBytes(StandardCharsets.UTF_8).length;
            if (len <= largeBudget) {
                fitted.put(entry.getKey(), val);
            } else {
                fitted.put(entry.getKey(), tailUtf8(val, largeBudget));
            }
        }

        String rendered = renderSections(fitted);
        byte[] renderedBytes = rendered.getBytes(StandardCharsets.UTF_8);
        if (renderedBytes.length > limit) {
            rendered = tailUtf8(rendered, limit);
            renderedBytes = rendered.getBytes(StandardCharsets.UTF_8);
        }
        return new CompactLog(rendered, renderedBytes.length, true);
    }

    public static String sanitizeLogText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String text = ANSI.matcher(raw).replaceAll("");
        text = text.replace("\r\n", "\n").replace('\r', '\n').replace('\0', ' ');
        text = BEARER.matcher(text).replaceAll("$1<redacted>");
        text = API_KEY.matcher(text).replaceAll("<redacted-key>");
        text = JWT.matcher(text).replaceAll("<redacted-jwt>");
        text = EMAIL.matcher(text).replaceAll("<redacted-email>");
        text = ANDROID_DATA_PATH.matcher(text).replaceAll("<app-path>");
        text = IPV4.matcher(text).replaceAll("<ip>");

        // Collapse duplicate consecutive lines and drop noisy blank runs.
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(Math.min(text.length(), 8192));
        String prev = null;
        int repeatCount = 0;
        for (String line : lines) {
            String trimmed = line.stripTrailing();
            if (trimmed.isEmpty()) continue;
            if (trimmed.equals(prev)) {
                repeatCount++;
                continue;
            }
            if (repeatCount > 0) {
                out.append("  [repeated x").append(repeatCount).append("]\n");
                repeatCount = 0;
            }
            if (trimmed.length() > 512) trimmed = trimmed.substring(0, 512) + "...";
            out.append(trimmed).append('\n');
            prev = trimmed;
        }
        if (repeatCount > 0) {
            out.append("  [repeated x").append(repeatCount).append("]\n");
        }
        return out.toString().trim();
    }

    public static RuntimeReport buildRuntimeReport(
            String reportId,
            String appVersion,
            int versionCode,
            String guestOsRaw,
            String graphicsProfileRaw,
            int vcpuCount,
            int vmRamMb,
            String operation,
            String detail,
            String exitReason,
            String consoleTail,
            String mavkTail,
            String displayTail,
            String crosvmTail,
            Set<String> observedEvents,
            DeviceInfo device) {
        String guestOs = normalizeGuestOs(guestOsRaw);
        String graphics = normalizeGraphicsProfile(graphicsProfileRaw);
        int clampedCpu = Math.max(0, Math.min(128, vcpuCount));
        int clampedRam = Math.max(0, Math.min(131072, vmRamMb));
        Classification cls = classifyRuntimeFailure(
                guestOs, graphics, clampedCpu, operation, detail, exitReason, consoleTail, mavkTail, observedEvents);

        LinkedHashMap<String, String> sections = new LinkedHashMap<>();
        if (exitReason != null && !exitReason.isBlank()) sections.put("exit_reasons", exitReason);
        if (detail != null && !detail.isBlank()) sections.put("error_detail", detail);
        if (observedEvents != null && !observedEvents.isEmpty()) {
            sections.put("vm_events", String.join(" -> ", observedEvents));
        }
        if (displayTail != null && !displayTail.isBlank()) sections.put("display", displayTail);
        if (mavkTail != null && !mavkTail.isBlank()) sections.put("mavk", mavkTail);
        if (crosvmTail != null && !crosvmTail.isBlank()) sections.put("crosvm", crosvmTail);
        if (consoleTail != null && !consoleTail.isBlank()) sections.put("guest_console", consoleTail);

        CompactLog log = compactLogs(sections, MAX_REPORT_LOG_BYTES);
        return new RuntimeReport(
                boundedClean(reportId, 64, "unknown"),
                boundedClean(appVersion, 64, "unknown"),
                Math.max(1, versionCode),
                guestOs,
                graphics,
                clampedCpu,
                clampedRam,
                cls.stage(),
                cls.errorCode(),
                cls.errorSignature(),
                device,
                boundedClean(exitReason, 256, "none"),
                log.text(),
                log.utf8Bytes(),
                log.truncated());
    }

    public static AvfSnapshotRecord buildAvfSnapshot(
            String snapshotId,
            String appVersion,
            int versionCode,
            String guestOsRaw,
            String graphicsProfileRaw,
            int vcpuCount,
            int vmRamMb,
            boolean avfPassed,
            String statusRaw,
            String firstFailingStage,
            String firstFailureCode,
            DeviceInfo device,
            String avfModuleVersion,
            String avfSnapshotHash,
            Map<String, String> summarySections) {
        return buildAvfSnapshot(snapshotId, appVersion, versionCode, guestOsRaw, graphicsProfileRaw,
                vcpuCount, vmRamMb, avfPassed, statusRaw, firstFailingStage, firstFailureCode, device,
                avfModuleVersion, avfSnapshotHash, null, summarySections);
    }

    public static AvfSnapshotRecord buildAvfSnapshot(
            String snapshotId,
            String appVersion,
            int versionCode,
            String guestOsRaw,
            String graphicsProfileRaw,
            int vcpuCount,
            int vmRamMb,
            boolean avfPassed,
            String statusRaw,
            String firstFailingStage,
            String firstFailureCode,
            DeviceInfo device,
            String avfModuleVersion,
            String avfSnapshotHash,
            ReadinessSummary readiness,
            Map<String, String> summarySections) {
        String guestOs = normalizeGuestOs(guestOsRaw);
        String graphics = normalizeGraphicsProfile(graphicsProfileRaw);
        int clampedCpu = Math.max(0, Math.min(128, vcpuCount));
        int clampedRam = Math.max(0, Math.min(131072, vmRamMb));
        String status = statusRaw == null ? "INSUFFICIENT_DATA" : statusRaw.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("COMPATIBLE", "NEEDS_WORK", "INCOMPATIBLE", "INSUFFICIENT_DATA").contains(status)) {
            status = "INSUFFICIENT_DATA";
        }
        Classification cls = classifyAvfSnapshot(status, firstFailingStage, firstFailureCode, graphics, clampedCpu);
        CompactLog log = compactLogs(summarySections, MAX_SNAPSHOT_LOG_BYTES);
        String hash = (avfSnapshotHash != null && avfSnapshotHash.matches("[a-f0-9]{64}")) ? avfSnapshotHash : "";
        ReadinessSummary rd = readiness != null ? readiness
                : new ReadinessSummary(avfPassed ? "ready_single_cpu" : "not_tested", "not_tested",
                "not_tested", "not_tested", clampedCpu > 1 && avfPassed, "unknown");
        return new AvfSnapshotRecord(
                boundedClean(snapshotId, 64, "unknown"),
                boundedClean(appVersion, 64, "unknown"),
                Math.max(1, versionCode),
                guestOs,
                graphics,
                clampedCpu,
                clampedRam,
                avfPassed,
                status,
                cls.stage(),
                cls.errorCode(),
                cls.errorSignature(),
                device,
                boundedClean(avfModuleVersion, 96, "unavailable"),
                hash,
                ReadinessSummary.UBUNTU_VERDICTS.contains(rd.ubuntuVerdict()) ? rd.ubuntuVerdict() : "not_tested",
                ReadinessSummary.WINDOWS_VERDICTS.contains(rd.windowsVerdict()) ? rd.windowsVerdict() : "not_tested",
                ReadinessSummary.GPU_VERDICTS.contains(rd.gpuAccelVerdict()) ? rd.gpuAccelVerdict() : "not_tested",
                ReadinessSummary.SOFT_VERDICTS.contains(rd.softRenderVerdict()) ? rd.softRenderVerdict() : "not_tested",
                rd.multicoreReady(),
                boundedClean(rd.gpuVendor(), 32, "unknown"),
                boundedClean(rd.gpuDriverVersion(), 64, "unknown"),
                boundedClean(rd.gpuFailStage(), 48, "not_tested"),
                Math.max(0, Math.min(128, rd.windowsSmpCpus())),
                boundedClean(rd.windowsAcpiTables(), 128, "none"),
                log.text(),
                log.utf8Bytes(),
                log.truncated());
    }

    private static String renderSections(Map<String, String> sections) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sections.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(e.getKey()).append("]\n").append(e.getValue()).append('\n');
        }
        return sb.toString().trim();
    }

    private static String tailUtf8(String text, int maxBytes) {
        String marker = "[...truncated...]\n";
        byte[] markerBytes = marker.getBytes(StandardCharsets.UTF_8);
        int keep = Math.max(0, maxBytes - markerBytes.length);
        byte[] src = text.getBytes(StandardCharsets.UTF_8);
        if (src.length <= maxBytes) return text;
        int start = Math.max(0, src.length - keep);
        // Advance to a valid UTF-8 leading byte (not 10xxxxxx)
        while (start < src.length && (src[start] & 0xC0) == 0x80) start++;
        // Prefer starting on a newline boundary if within the first 256 bytes
        int nlLimit = Math.min(src.length, start + 256);
        for (int i = start; i < nlLimit; i++) {
            if (src[i] == '\n') {
                start = i + 1;
                break;
            }
        }
        String tail = new String(src, start, src.length - start, StandardCharsets.UTF_8);
        return marker + tail;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String boundedCode(String raw) {
        if (raw == null || raw.isBlank()) return "UNKNOWN";
        String cleaned = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]+", "_");
        cleaned = cleaned.replaceAll("^_+|_+$", "");
        if (cleaned.isEmpty()) return "UNKNOWN";
        return cleaned.length() <= 64 ? cleaned : cleaned.substring(0, 64);
    }

    private static String boundedClean(String raw, int maxLen, String fallback) {
        if (raw == null) return fallback;
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ').trim();
        if (cleaned.isEmpty()) return fallback;
        return cleaned.length() <= maxLen ? cleaned : cleaned.substring(0, maxLen);
    }
}
