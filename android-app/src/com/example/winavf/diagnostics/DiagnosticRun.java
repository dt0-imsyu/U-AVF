// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/** Evidence from one diagnostic run. Missing observations are never inferred as passes. */
public final class DiagnosticRun {
    public static final int SCHEMA = 4;
    public enum Stage {
        ANDROID_AVF, VM_CONFIG, VM_CREATE, VM_START, CPU, MEMORY, UBOOT, UEFI, FDT, PCI, VIRTIO_BLOCK,
        GPT_ESP, EFI_LOADER, LINUX_KERNEL, LINUX_USERSPACE, STORAGE, VSOCK,
        SHUTDOWN, RESTART, LIFECYCLE_RECOVERY, VIRTUAL_DISPLAY, SOFTWARE_DESKTOP,
        VIRGL, MAVK, WINDOWS_BOOT, AUDIO_TRANSPORT, INPUT_TRANSPORT, LLVMPIPE, H264_TRANSPORT, SOFTPIPE, ISO_RO_DISK
    }
    public enum Status { PASS, FAIL, UNSUPPORTED, NOT_TESTED, TIMEOUT }
    public record Result(Status status, String code, String detail) {
        public Result {
            if (status == null) throw new IllegalArgumentException("Missing diagnostic status");
            code = bounded(code, 96);
            detail = bounded(detail, 2048);
        }
    }
    private final Instant timestamp;
    private final EnumMap<Stage, Result> results = new EnumMap<>(Stage.class);
    private final java.util.function.BiConsumer<Stage, Result> observer;

    public DiagnosticRun() { this(Instant.now()); }
    public DiagnosticRun(Instant timestamp) { this(timestamp, (stage, result) -> {}); }
    public DiagnosticRun(Instant timestamp, java.util.function.BiConsumer<Stage, Result> observer) {
        this.timestamp = java.util.Objects.requireNonNull(timestamp);
        this.observer = java.util.Objects.requireNonNull(observer);
        for (Stage stage : Stage.values())
            // Pending, not a result: no evidence was produced for this stage yet.
            // attributeBlockedStages() replaces the detail when an earlier stage
            // failed, so the report never shows an unexplained placeholder.
            results.put(stage, new Result(Status.NOT_TESTED, "NOT_YET_OBSERVED", ""));
    }
    public Instant timestamp() { return timestamp; }
    public synchronized void record(Stage stage, Status status, String code, String detail) {
        Result result = new Result(status, code, detail);
        if (!result.equals(results.put(java.util.Objects.requireNonNull(stage), result))) {
            observer.accept(stage, result);
        }
    }

    /**
     * Marks every stage that is still unobserved as blocked by the first failed
     * stage in the boot order. A stage that never ran because an earlier stage
     * failed is not a failure of its own subsystem, and it must not look like a
     * silent stop: the blocking stage and its code are recorded in the detail.
     */
    public synchronized void attributeBlockedStages() {
        Stage blocker = null;
        for (Stage stage : ORDER) {
            Result r = result(stage);
            if (r.status() == Status.FAIL || r.status() == Status.TIMEOUT
                    || r.status() == Status.UNSUPPORTED) {
                blocker = stage;
                break;
            }
        }
        if (blocker == null) return;
        Result cause = result(blocker);
        String reason = "blocked_by=" + blocker + " code=" + cause.code();
        for (Stage stage : ORDER) {
            Result r = result(stage);
            if (r.status() != Status.NOT_TESTED || r.detail().startsWith("blocked_by=")) continue;
            String detail = r.detail().isEmpty() ? reason : r.detail() + "; " + reason;
            results.put(stage, new Result(Status.NOT_TESTED, "BLOCKED_BY_EARLIER_STAGE", detail));
        }
    }
    /** Boot order used to decide which unobserved stage was blocked and by what. */
    private static final Stage[] ORDER = {
        Stage.ANDROID_AVF, Stage.VM_CONFIG, Stage.VM_CREATE, Stage.VM_START, Stage.CPU, Stage.MEMORY, Stage.UBOOT, Stage.UEFI,
        Stage.FDT, Stage.PCI, Stage.VIRTIO_BLOCK, Stage.GPT_ESP, Stage.EFI_LOADER,
        Stage.LINUX_KERNEL, Stage.LINUX_USERSPACE, Stage.STORAGE, Stage.VSOCK,
        Stage.SHUTDOWN, Stage.RESTART, Stage.LIFECYCLE_RECOVERY, Stage.VIRTUAL_DISPLAY,
        Stage.SOFTWARE_DESKTOP, Stage.VIRGL, Stage.MAVK, Stage.WINDOWS_BOOT,
        Stage.AUDIO_TRANSPORT, Stage.INPUT_TRANSPORT, Stage.LLVMPIPE, Stage.H264_TRANSPORT, Stage.SOFTPIPE
    };
    public synchronized Result result(Stage stage) { return results.get(stage); }
    public synchronized Map<Stage, Result> results() { return Map.copyOf(results); }

    public synchronized String verdict() {
        if (result(Stage.ANDROID_AVF).status() == Status.UNSUPPORTED) return "AVF unavailable";
        if (failed(Stage.UEFI) || failed(Stage.PCI) || failed(Stage.GPT_ESP))
            return "Platform checks did not pass";
        if (!passed(Stage.LINUX_KERNEL) || !passed(Stage.LINUX_USERSPACE))
            return "Diagnostic incomplete";
        if (!passed(Stage.STORAGE) || !passed(Stage.VSOCK) || !passed(Stage.SHUTDOWN))
            return "Diagnostic incomplete";
        if (passed(Stage.SOFTWARE_DESKTOP)) return "Compatible with software graphics";
        if (passed(Stage.VIRGL) || passed(Stage.MAVK)) return "Fully compatible for tested features";
        if (failed(Stage.VIRTUAL_DISPLAY) || failed(Stage.SOFTWARE_DESKTOP)
                || failed(Stage.VIRGL) || failed(Stage.MAVK)) return "VM boots but desktop unavailable";
        return "Headless Linux only";
    }
    public synchronized String report() {
        StringBuilder out = new StringBuilder("DIAGNOSTIC_SCHEMA=").append(SCHEMA)
                .append("\nTESTED_AT_UTC=").append(timestamp).append('\n');
        for (Stage stage : Stage.values()) {
            Result r = result(stage);
            out.append(stage).append('=').append(r.status()).append(" code=").append(r.code())
                    .append(" detail=").append(r.detail()).append('\n');
        }
        return out.append("VERDICT=").append(verdict()).append('\n').toString();
    }
    public synchronized boolean passed(Stage stage) { return result(stage).status() == Status.PASS; }
    private boolean failed(Stage stage) {
        Status value = result(stage).status();
        return value == Status.FAIL || value == Status.UNSUPPORTED || value == Status.TIMEOUT;
    }
    private static String bounded(String value, int limit) {
        if (value == null) return "";
        String safe = value.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ');
        return safe.substring(0, Math.min(limit, safe.length()));
    }
}
