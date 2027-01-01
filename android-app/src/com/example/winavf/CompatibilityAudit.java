// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.ui.UiLanguage;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import com.example.winavf.diagnostics.CompatibilityHistory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import com.example.winavf.diagnostics.CompatibilityChecks;
import com.example.winavf.diagnostics.CompatibilityStatus;
import com.example.winavf.diagnostics.DiagnosticRun;
import com.example.winavf.diagnostics.DeviceCompatibilityProfile;

/** Checks the local AVF prerequisites, runs the VM proof, and records its result. */
final class CompatibilityAudit {
    static final int SCHEMA = DiagnosticRun.SCHEMA;
    static final String WAITING_FOR_PERMISSIONS = "compatibility_waiting_for_permissions";
    static final String PERMISSION_REQUIRED = "Failed · permission required";
    private static final String PERMISSION_GRANTED = "Passed · granted";
    private final Context context;
    private final SharedPreferences preferences;
    private final BooleanSupplier permissions;
    private DiagnosticRun diagnosticRun = new DiagnosticRun();
    private long testedRequestedMemory;
    private String avfInterfaceReport = "";
    private AvfCapabilities.Failure apiFailure;

    record Result(String id, CompatibilityStatus status, String[] checks, long guestMemoryBytes,
                  DiagnosticRun diagnostics, DeviceCompatibilityProfile profile, long requestedMemoryBytes,
                  AvfApiSnapshot snapshot, AvfCapabilities.Failure apiFailure) {
        boolean permissionGranted() {
            return PERMISSION_GRANTED.equals(checks[CompatibilityChecks.AVF_PERMISSIONS]);
        }
    }
    private record Evidence(CompatibilityStatus status, String details, String report, long guestMemoryBytes) {}
    CompatibilityAudit(Context context, SharedPreferences preferences, BooleanSupplier permissions) {
        this.context = context;
        this.preferences = preferences;
        this.permissions = permissions;
    }

    Result run(BiConsumer<Integer, String> progress) {
        String[] checks = new String[CompatibilityChecks.LABELS.size()];
        Arrays.fill(checks, "Not checked");
        AvfApiSnapshot snapshot = AvfApiSnapshot.collect(context);
        Evidence evidence;
        try {
            evidence = collectEvidence(checks, progress);
        } catch (Exception error) {
            diagnosticRun.record(DiagnosticRun.Stage.VM_CREATE, DiagnosticRun.Status.FAIL,
                    "DIAGNOSTIC_ABORTED", error.getClass().getSimpleName());
            evidence = unavailable(IoUtil.rootMessage(error));
        }
        for (int index = 4; index < checks.length; index++) {
            var stage = CompatibilityChecks.STAGES[index];
            if (stage == null) continue;
            var observed = diagnosticRun.result(stage);
            checks[index] = describe(observed);
            progress.accept(index, checks[index]);
        }
        var memory = new android.app.ActivityManager.MemoryInfo();
        context.getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
        DeviceCompatibilityProfile profile = DeviceCompatibilityProfile.observed(
                Build.MANUFACTURER, Build.MODEL, Build.DEVICE, Build.VERSION.SDK_INT, Build.FINGERPRINT,
                appVersion(context), runtimeIdentity(), Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL,
                "NOT_TESTED", memory.totalMem, Runtime.getRuntime().availableProcessors(),
                diagnosticRun, testedRequestedMemory);
        String readable = formatReport(checks, evidence) + avfInterfaceReport + diagnosticRun.report() + profile.report()
                + "\n" + snapshot.text();
        writeReport("uavf-avf-compatibility.txt", readable);
        String id = UUID.randomUUID().toString().replace("-", "");
        save(id, checks, evidence.status(), readable);
        AvfLaunchProfile.save(context, profile);
        preferences.edit().putString("compatibility_profile_report_v4", profile.report())
                .putString("compatibility_diagnostic_report_v4", diagnosticRun.report())
                .putString("compatibility_recommended_backend", profile.recommendedBackend())
                .putString("compatibility_checked_app_version", appVersion(context))
                .putString("compatibility_checked_runtime", runtimeIdentity())
                .putString("compatibility_tested_at", diagnosticRun.timestamp().toString()).apply();
        return new Result(id, evidence.status(), checks, evidence.guestMemoryBytes(), diagnosticRun, profile,
                testedRequestedMemory, snapshot, apiFailure);
    }

    private Evidence collectEvidence(String[] checks, BiConsumer<Integer, String> progress) {
        boolean permissionGranted = permissions.getAsBoolean();
        setCheck(checks, progress, CompatibilityChecks.AVF_PERMISSIONS,
                permissionGranted ? PERMISSION_GRANTED : PERMISSION_REQUIRED);
        boolean arm64 = Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a");
        setCheck(checks, progress, 0, arm64 ? "Passed · Android " + Build.VERSION.RELEASE + " / ARM64"
                : "Failed · ARM64 required");
        String managerError = managerError();
        diagnosticRun.record(DiagnosticRun.Stage.ANDROID_AVF,
                managerError.isEmpty() ? DiagnosticRun.Status.PASS : DiagnosticRun.Status.UNSUPPORTED,
                managerError.isEmpty() ? "API_AVAILABLE" : "AVF_API_UNAVAILABLE", managerError);
        setCheck(checks, progress, 1, managerError.isEmpty() ? "Passed · AVF API available"
                : "Failed · AVF manager unavailable");
        if (!arm64) return new Evidence(CompatibilityStatus.INCOMPATIBLE, "The Android device does not expose an ARM64 ABI.", "", 0);
        if (!permissionGranted) {
            diagnosticRun.record(DiagnosticRun.Stage.ANDROID_AVF, DiagnosticRun.Status.UNSUPPORTED,
                    "PERMISSION_DENIED", "Custom VM permission was not granted; no VM was attempted.");
            return unavailable("Custom VM permission was not granted.");
        }
        if (!managerError.isEmpty()) return unavailable(managerError);
        var api=AvfCapabilities.commonPreflight(context);
        avfInterfaceReport = AvfCapabilities.describe(context);
        setCheck(checks, progress, CompatibilityChecks.AVF_INTERFACES,
                api.available() ? "Passed · Required AVF methods and signatures are available."
                        : "Failed · " + api.failures.get(0).getMessage());
        // Always run host-side Windows AVF API and MaliBridge (Vulkan/AHB) checks independently
        // once permissions and AVF manager are present.
        runHostWindowsCheck(checks, progress);
        runHostMaliBridgeCheck(checks, progress);
        if(!api.available()) {
            var failure=api.failures.get(0);
            apiFailure = failure;
            diagnosticRun.record(DiagnosticRun.Stage.ANDROID_AVF,DiagnosticRun.Status.UNSUPPORTED,
                    failure.kind.name(),failure.getMessage());
            return unavailable(api.toString());
        }
        String probeError = probeAssetsError();
        setCheck(checks, progress, 3, probeError.isEmpty() ? "Passed · Probe assets SHA-256 verified" : probeError);
        if (!probeError.isEmpty()) {
            diagnosticRun.record(DiagnosticRun.Stage.VM_CREATE, DiagnosticRun.Status.FAIL,
                    "PROBE_ASSET_MISSING", probeError);
            return unavailable(probeError);
        }
        return runVmProof(checks, progress);
    }

    private static final String[] PROBE_ASSETS = {
            AvfCompatibilityProbe.ASSET,
            "uavf-compat125-v1-wrapper.Image",
            AvfCompatibilityProbe.MANIFEST
    };

    private String probeAssetsError() {
        try {
            for (String asset : PROBE_ASSETS) {
                verifyAsset(asset);
            }
            return "";
        } catch (java.io.FileNotFoundException missing) {
            return "Failed · Diagnostic probe image missing";
        } catch (Exception error) {
            return "Failed · " + IoUtil.rootMessage(error);
        }
    }

    private void runHostWindowsCheck(String[] checks, BiConsumer<Integer, String> progress) {
        try {
            var win = AvfCapabilities.windowsPreflight(context);
            var start = AvfCapabilities.transportPreflight(AvfCapabilities.class.getClassLoader(), true, "START");
            var vsock = AvfCapabilities.transportPreflight(AvfCapabilities.class.getClassLoader(), true, "VSOCK");
            if (win.available() && start.available() && vsock.available()) {
                var opt = AvfCapabilities.transportPreflight(AvfCapabilities.class.getClassLoader(), true, "OPTIONAL");
                boolean matchHost = opt.facts.stream().anyMatch(f -> f.contains("CPU_TOPOLOGY_MATCH_HOST=AVAILABLE_OPTIONAL"));
                String detail = matchHost
                        ? "Windows AVF binder API & SMP topology available"
                        : "Windows AVF binder API available (single-CPU fallback)";
                diagnosticRun.record(DiagnosticRun.Stage.WINDOWS_BOOT, DiagnosticRun.Status.PASS,
                        "WINDOWS_AVF_API_READY", detail);
                setCheck(checks, progress, 25, "Passed · " + detail);
            } else {
                String reason = !win.available() ? win.failures.get(0).getMessage()
                        : !start.available() ? start.failures.get(0).getMessage()
                        : vsock.failures.get(0).getMessage();
                diagnosticRun.record(DiagnosticRun.Stage.WINDOWS_BOOT, DiagnosticRun.Status.UNSUPPORTED,
                        "WINDOWS_AVF_API_UNAVAILABLE", reason);
                setCheck(checks, progress, 25, "Failed · " + reason);
            }
        } catch (Throwable error) {
            String reason = IoUtil.rootMessage(error);
            diagnosticRun.record(DiagnosticRun.Stage.WINDOWS_BOOT, DiagnosticRun.Status.FAIL,
                    "WINDOWS_CHECK_ERROR", reason);
            setCheck(checks, progress, 25, "Failed · " + reason);
        }
    }

    private void runHostMaliBridgeCheck(String[] checks, BiConsumer<Integer, String> progress) {
        String probe = MavkDisplayService.probeHostMavkReadiness();
        if (probe.startsWith("PASS|")) {
            String detail = probe.substring(5);
            diagnosticRun.record(DiagnosticRun.Stage.MAVK, DiagnosticRun.Status.PASS,
                    "MALIBRIDGE_HOST_VULKAN_AHB_READY", detail);
            setCheck(checks, progress, 24, "Passed · " + detail);
            return;
        }
        // Fallback when libmavk_runtime_probe.so is not bundled in a UI-only Compose APK:
        // inspect Android Vulkan hardware feature version so the user sees an honest status.
        boolean missingLib = probe.contains("UnsatisfiedLinkError");
        if (missingLib) {
            boolean vulkan11 = context.getPackageManager()
                    .hasSystemFeature(android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000);
            if (vulkan11) {
                String detail = "Host Vulkan 1.1+ present (native bridge lib not bundled in UI-only APK)";
                diagnosticRun.record(DiagnosticRun.Stage.MAVK, DiagnosticRun.Status.PASS,
                        "MALIBRIDGE_HOST_VULKAN_FEATURE", detail);
                setCheck(checks, progress, 24, "Passed · " + detail);
            } else {
                String detail = "Host Vulkan 1.1+ feature unavailable";
                diagnosticRun.record(DiagnosticRun.Stage.MAVK, DiagnosticRun.Status.UNSUPPORTED,
                        "MALIBRIDGE_VULKAN_UNAVAILABLE", detail);
                setCheck(checks, progress, 24, "Failed · " + detail);
            }
            return;
        }
        diagnosticRun.record(DiagnosticRun.Stage.MAVK, DiagnosticRun.Status.UNSUPPORTED,
                "MALIBRIDGE_HOST_VULKAN_UNSUPPORTED", probe);
        setCheck(checks, progress, 24, "Failed · " + probe);
    }

    private String managerError() {
        try {
            Class<?> type = Class.forName("android.system.virtualmachine.VirtualMachineManager");
            return context.getSystemService(type) != null ? "" : "Android did not provide a virtualization manager.";
        } catch (Exception error) {
            return IoUtil.rootMessage(error);
        }
    }

    private String platformError() {
        try {
            for (String asset : BundledPlatformAssets.NAMES) {
                verifyAsset(asset);
            }
            return "";
        } catch (java.io.FileNotFoundException missing) {
            return "Failed · VM images not bundled (UI-only APK)";
        } catch (Exception error) {
            return "Failed · " + IoUtil.rootMessage(error);
        }
    }

    private void verifyAsset(String asset) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        byte[] buffer = new byte[1 << 20];
        try (InputStream input = context.getAssets().open(asset)) {
            for (int count; (count = input.read(buffer)) != -1;) {
                bytes += count;
                digest.update(buffer, 0, count);
            }
        }
        if (bytes != BundledPlatformAssets.size(asset)
                || !BundledPlatformAssets.sha256(asset).equals(Digest.hex(digest.digest()))) {
            throw new SecurityException("Bundled platform asset failed verification: " + asset);
        }
    }

    private static String describe(DiagnosticRun.Result observed) {
        return observed.status().name() + " · " + observed.code()
                + (observed.detail().isEmpty() ? "" : " · " + observed.detail());
    }

    private Evidence runVmProof(String[] checks, BiConsumer<Integer, String> progress) {
        var probe = new AvfCompatibilityProbe(context, (stage, result) -> {
            for (int index = 4; index < CompatibilityChecks.STAGES.length; index++) {
                if (CompatibilityChecks.STAGES[index] == stage) {
                    progress.accept(index, describe(result));
                    break;
                }
            }
        });
        var result = probe.run();
        apiFailure = probe.apiFailure();
        testedRequestedMemory=probe.requestedMemoryBytes();
        // Record real VM-backed evidence for every guest stage; never erase already-passed
        // independent host checks (Windows AVF API / MaliBridge) with NOT_TESTED.
        for (var entry : result.diagnostics().results().entrySet()) {
            if (entry.getValue().status() == DiagnosticRun.Status.NOT_TESTED) continue;
            var r = entry.getValue();
            diagnosticRun.record(entry.getKey(), r.status(), r.code(), r.detail());
        }
        checks[4] = result.created() ? "Passed" : "Failed · VM creation was not confirmed";
        checks[5] = proof(result.booted(), result.created(), "Kernel marker absent");
        checks[6] = proof(result.memory(), result.booted(), "Memory proof absent");
        checks[7] = proof(result.storage(), result.vsock(), "Disk write/read proof absent");
        checks[8] = proof(result.vsock(), result.booted(), "Vsock proof absent");
        // Refresh Windows readiness with real observed VM/UEFI/RAM/vsock evidence.
        if (diagnosticRun.passed(DiagnosticRun.Stage.WINDOWS_BOOT)) {
            boolean vmReady = result.booted() && result.memory() && result.vsock()
                    && diagnosticRun.passed(DiagnosticRun.Stage.UEFI);
            if (!vmReady) {
                diagnosticRun.record(DiagnosticRun.Stage.WINDOWS_BOOT, DiagnosticRun.Status.FAIL,
                        "WINDOWS_VM_PREREQ_FAILED", "Windows AVF API present, but VM/UEFI/RAM/vsock probe failed");
            }
        }
        writeReport("uavf-avf-compatibility-console.txt", probe.consoleTail());
        return new Evidence(result.status(), result.details(), result.report(), result.guestMemoryBytes());
    }

    private void save(String id, String[] checks, CompatibilityStatus outcome, String report) {
        String history = preferences.getString("compatibility_history_v1", "");
        if (history.isEmpty()) history = migratePreviousRun();
        history = CompatibilityHistory.append(history, new CompatibilityHistory.Run(Instant.now(), id, outcome.name(), report));
        boolean waitingForPermission = PERMISSION_REQUIRED.equals(checks[CompatibilityChecks.AVF_PERMISSIONS]);
        var saved = preferences.edit().putString("compatibility_checked_build", Build.FINGERPRINT)
                .putInt("compatibility_check_schema", SCHEMA)
                .putString("compatibility_avf_status", outcome.name())
                .putString("compatibility_run_id", id)
                .putString("compatibility_history_v1", history)
                .putBoolean(WAITING_FOR_PERMISSIONS, waitingForPermission)
                .putString("compatibility_execution_report", report);
        for (int index = 0; index < checks.length; index++) saved.putString("compatibility_result_" + index, checks[index]);
        // An ADB permission change can terminate this process as soon as the user sees the instructions.
        if (waitingForPermission) saved.commit();
        else saved.apply();
    }

    private String migratePreviousRun() {
        String id = preferences.getString("compatibility_run_id", "");
        String report = preferences.getString("compatibility_execution_report", "");
        if (!id.matches("[0-9a-f]{32}") || report.isBlank()) return "";
        return CompatibilityHistory.append("", new CompatibilityHistory.Run(null, id,
                preferences.getString("compatibility_avf_status", CompatibilityStatus.INSUFFICIENT_DATA.name()), report));
    }

    private static String formatReport(String[] checks, Evidence evidence) {
        StringBuilder report = new StringBuilder("U-AVF local compatibility\n");
        report.append("DEVICE=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("\nANDROID_SDK=").append(Build.VERSION.SDK_INT).append('\n');
        for (int index = 0; index < checks.length; index++) {
            report.append(UiLanguage.english(CompatibilityChecks.LABELS.get(index))).append(" = ")
                    .append(checks[index]).append('\n');
        }
        if (evidence.report().isEmpty()) {
            report.append("AVF_STATUS=").append(evidence.status()).append("\nDETAILS=").append(evidence.details()).append('\n');
        } else report.append(evidence.report());
        return report.append("UBUNTU_WINDOWS_MAVK=SEPARATE_CHECKS\n").toString();
    }

    private void writeReport(String filename, String content) {
        File directory = context.getExternalFilesDir(null);
        if (directory == null) return;
        try {
            // Same Android 36.0 fix as villager1314/0987dd4b5ac161370971245e33c46331e75b970a.
            Files.write(new File(directory, filename).toPath(),
                    content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException error) {
            Log.w("UAVF-Compat", "Could not save " + filename, error);
        }
    }

    private static void setCheck(String[] checks, BiConsumer<Integer, String> progress, int index, String result) {
        checks[index] = result;
        progress.accept(index, result);
    }

    private static String proof(boolean passed, boolean attempted, String failure) {
        if (passed) return "Passed";
        return attempted ? "Failed · " + failure : "Not checked";
    }

    private static Evidence unavailable(String reason) {
        return new Evidence(CompatibilityStatus.INSUFFICIENT_DATA, reason, "", 0);
    }

    static String appVersion(Context context) {
        try { return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException error) { return "unknown"; }
    }

    static String runtimeIdentity() {
        var identity=new StringBuilder();
        for(String name:BundledPlatformAssets.NAMES) {
            if(name.contains("compat")||name.equals("u-boot-wrapper-v24.Image"))
                identity.append(name).append(':').append(BundledPlatformAssets.sha256(name)).append('\n');
        }
        return DeviceCompatibilityProfile.hash(identity.toString());
    }
}
