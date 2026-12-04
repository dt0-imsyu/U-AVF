// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/** A recommendation requires observed guest evidence and never mutates a workspace. */
public record DeviceCompatibilityProfile(
        String manufacturer, String model, String device, int api,
        String buildHash, String appVersion, String runtimeHash, String soc, String gpu,
        long hostMemoryBytes, int hostCpuCount, Instant testedAt, DiagnosticRun diagnostics,
        String recommendedBackend, String recommendedRenderer, String recommendedTransport,
        long recommendedMemoryBytes, String recommendedTopology, String confidence) {

    public DeviceCompatibilityProfile {
        Objects.requireNonNull(diagnostics);
        Objects.requireNonNull(testedAt);
        if (!buildHash.matches("[0-9a-f]{64}") || !runtimeHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Profile identity must use SHA-256");
        if (api < 1 || hostMemoryBytes < 0 || hostCpuCount < 1 || recommendedMemoryBytes < 0)
            throw new IllegalArgumentException("Invalid device resources");
    }
    public static DeviceCompatibilityProfile observed(String manufacturer, String model, String device,
            int api, String fingerprint, String appVersion, String runtimeHash, String soc, String gpu,
            long hostMemoryBytes, int hostCpuCount, DiagnosticRun run, long testedGuestMemory) {
        String backend = "", renderer = "", transport = "";
        boolean safe = run.passed(DiagnosticRun.Stage.LINUX_USERSPACE)
                && run.passed(DiagnosticRun.Stage.MEMORY) && run.passed(DiagnosticRun.Stage.CPU)
                && run.passed(DiagnosticRun.Stage.STORAGE) && run.passed(DiagnosticRun.Stage.VSOCK)
                && run.passed(DiagnosticRun.Stage.SHUTDOWN) && testedGuestMemory > 0;
        if (safe && run.passed(DiagnosticRun.Stage.SOFTWARE_DESKTOP)) {
            backend = "platform-default"; renderer = "software"; transport = "raw";
        } else if (safe && run.passed(DiagnosticRun.Stage.VIRGL)) {
            backend = "virglrenderer"; renderer = "virgl"; transport = "raw";
        } else if (safe && run.passed(DiagnosticRun.Stage.MAVK)) {
            backend = "existing-mavk"; renderer = "mavk"; transport = "ahb";
        } else if (safe) {
            backend = "headless"; renderer = "none"; transport = "console";
        }
        // No guess from SoC/vendor, library presence or successful VM creation.
        return new DeviceCompatibilityProfile(manufacturer, model, device, api, hash(fingerprint),
                appVersion, runtimeHash, soc, gpu, hostMemoryBytes, hostCpuCount, run.timestamp(), run,
                backend, renderer, transport, backend.isEmpty() ? 0 : testedGuestMemory,
                backend.isEmpty() ? "" : "CPU_TOPOLOGY_ONE_CPU",
                backend.isEmpty() ? "incomplete" : "on-device-observations-only");
    }
    public boolean current(String fingerprint, String appVersion, String runtimeHash) {
        return buildHash.equals(hash(fingerprint)) && this.appVersion.equals(appVersion)
                && this.runtimeHash.equals(runtimeHash);
    }
    public boolean recommendsDesktop() {
        return !recommendedBackend.isEmpty() && !"headless".equals(recommendedBackend);
    }
    public String report() {
        return "PROFILE_DEVICE=" + manufacturer + " " + model + " " + device
                + "\nPROFILE_SOC=" + soc + "\nPROFILE_GPU=" + gpu
                + "\nPROFILE_HOST_MEMORY_BYTES=" + hostMemoryBytes + "\nPROFILE_HOST_CPUS=" + hostCpuCount
                + "\nPROFILE_BUILD_SHA256=" + buildHash + "\nPROFILE_RUNTIME_SHA256=" + runtimeHash
                + "\nPROFILE_APP_VERSION=" + appVersion + "\nPROFILE_CONFIDENCE=" + confidence
                + "\nRECOMMENDED_BACKEND=" + recommendedBackend
                + "\nRECOMMENDED_RENDERER=" + recommendedRenderer
                + "\nRECOMMENDED_TRANSPORT=" + recommendedTransport
                + "\nRECOMMENDED_RAM_BYTES=" + recommendedMemoryBytes
                + "\nWORKSPACE_SETTINGS_CHANGED=NO\n";
    }
    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Objects.toString(value, "").getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
