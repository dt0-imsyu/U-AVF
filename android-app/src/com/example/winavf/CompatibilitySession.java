// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.diagnostics.CompatibilityChecks;
import com.example.winavf.diagnostics.CompatibilityStatus;
import com.example.winavf.ui.CompatibilityScreen;
import com.example.winavf.ui.ProductDialog;
import com.example.winavf.ui.UiLanguage;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.widget.Toast;
import com.example.winavf.runtime.VmLifecycle;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.json.JSONObject;

/** Owns a local compatibility run, its visible progress and its optional report. */
final class CompatibilitySession {
    private static final String SHARING = "compatibility_share_results";
    private final Activity activity;
    private final Handler ui;
    private final SharedPreferences preferences;
    private final VmLifecycle lifecycle;
    private final RuntimeDiagnostics diagnostics;
    private final BooleanSupplier vmRunning;
    private final BooleanSupplier hasPermissions;
    private final Supplier<String> appVersion;
    private final Runnable update;
    private final Runnable permissionFailure;

    private final String[] checks = new String[CompatibilityChecks.LABELS.size()];
    private CompatibilityStatus status = CompatibilityStatus.INSUFFICIENT_DATA;
    private boolean running;
    private static final String[] REPORT_CHECKS = {"arm64", "avf", "permissions", "platform", "created", "boot", "memory", "storage", "vsock"};

    CompatibilitySession(Activity activity, Handler ui, VmLifecycle lifecycle, RuntimeDiagnostics diagnostics,
                         BooleanSupplier vmRunning, BooleanSupplier hasPermissions, Supplier<String> appVersion,
                         Runnable update, Runnable permissionFailure) {
        this.activity = activity;
        this.ui = ui;
        this.preferences = activity.getPreferences(0);
        this.lifecycle = lifecycle;
        this.diagnostics = diagnostics;
        this.vmRunning = vmRunning;
        this.hasPermissions = hasPermissions;
        this.appVersion = appVersion;
        this.update = update;
        this.permissionFailure = permissionFailure;
        Arrays.fill(checks, "Not checked");
    }

    boolean running() { return running; }
    CompatibilityStatus status() { return status; }
    String check(int index) { return checks[index]; }
    boolean sharingDecided() { return preferences.contains(SHARING); }
    boolean sharing() { return preferences.getBoolean(SHARING, false); }
    void setSharing(boolean share) { preferences.edit().putBoolean(SHARING, share).apply(); }

    void bind(CompatibilityScreen view) {
        view.results(running, checks);
        String tested=preferences.getString("compatibility_tested_at", "");
        if(!running && !tested.isEmpty() && !"Not checked".equals(checks[0])) {
            try {
                tested=java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM)
                        .withLocale(UiLanguage.locale()).withZone(java.time.ZoneId.systemDefault())
                        .format(java.time.Instant.parse(tested));
            } catch(java.time.DateTimeException ignored) {}
            view.summary(tested);
        }
    }

    void confirmFirstRun() {
        ProductDialog.choosePrimary(activity, "Статистика совместимости",
                "Разрешите отправить результат этого теста в Firebase. Это поможет нам расширить список поддерживаемых устройств. Передаются модель, конфигурация и результаты проверки AVF.",
                new String[]{"Разрешить и начать", "Продолжить без отправки"}, 0, true, index -> {
                    setSharing(index == 0);
                    start();
                });
    }

    void start() {
        if (running) return;
        if (vmRunning.getAsBoolean() || !lifecycle.beginCompatibilityProbe()) {
            ProductDialog.notice(activity, "Проверка устройства", "Сначала завершите текущий сеанс VM.");
            return;
        }
        if (!hasPermissions.getAsBoolean()) {
            preferences.edit().putBoolean(CompatibilityAudit.WAITING_FOR_PERMISSIONS, true).apply();
        }
        prepareProgress();
        boolean shareRun = sharing();
        diagnostics.append("Проверка", "Событие", "Запущена проверка требований устройства");
        update.run();
        new Thread(() -> runProbe(shareRun), "U-AVF-readiness-check").start();
    }

    void restore() {
        readResult();
        if (VmLifecycle.compatibilityProbeActive()) {
            prepareProgress();
            ui.postDelayed(this::observeRestoredRun, 350);
        }
    }

    boolean waitingForPermissions() {
        return preferences.getBoolean(CompatibilityAudit.WAITING_FOR_PERMISSIONS,
                CompatibilityAudit.PERMISSION_REQUIRED.equals(checks[CompatibilityChecks.AVF_PERMISSIONS]));
    }

    void clearPermissionRetry() {
        preferences.edit().putBoolean(CompatibilityAudit.WAITING_FOR_PERMISSIONS, false).apply();
    }

    private void prepareProgress() {
        running = true;
        status = CompatibilityStatus.INSUFFICIENT_DATA;
        Arrays.fill(checks, "Waiting");
    }

    private void runProbe(boolean shareRun) {
        try {
            var result = new CompatibilityAudit(activity, preferences, hasPermissions).run(this::progress);
            Log.i("UAVF-Compat", "Audit done status=" + result.status()
                    + " perm=" + result.permissionGranted() + " share=" + shareRun + "/" + sharing());
            if (result.permissionGranted() && shareRun && sharing()) {
                new Thread(() -> upload(result), "U-AVF-compatibility-upload").start();
            }
        } finally {
            VmLifecycle.endCompatibilityProbe();
            ui.post(this::finish);
        }
    }

    private void progress(int index, String result) {
        ui.post(() -> {
            if (activity.isDestroyed() || !running) return;
            checks[index] = result;
            update.run();
        });
    }

    private void observeRestoredRun() {
        if (activity.isDestroyed()) return;
        if (VmLifecycle.compatibilityProbeActive()) ui.postDelayed(this::observeRestoredRun, 350);
        else finish();
    }

    private void finish() {
        if (activity.isDestroyed()) return;
        running = false;
        readResult();
        diagnostics.append("Check", "Event", "Compatibility result: " + status);
        update.run();
        if (waitingForPermissions()) permissionFailure.run();
    }

    private void readResult() {
        boolean current = preferences.getInt("compatibility_check_schema", 0) == CompatibilityAudit.SCHEMA
                && Build.FINGERPRINT.equals(preferences.getString("compatibility_checked_build", ""))
                && CompatibilityAudit.runtimeIdentity().equals(preferences.getString("compatibility_checked_runtime",""));
        status = CompatibilityStatus.INSUFFICIENT_DATA;
        if (current) {
            try {
                status = CompatibilityStatus.valueOf(
                        preferences.getString("compatibility_avf_status", "INSUFFICIENT_DATA"));
            } catch (IllegalArgumentException ignored) {}
        }
        for (int index = 0; index < checks.length; index++) {
            checks[index] = current ? preferences.getString("compatibility_result_" + index, "Not checked") : "Not checked";
        }
    }

    private void upload(CompatibilityAudit.Result result) {
        if (!sharing()) return;
        if (result.diagnostics().results().values().stream().anyMatch(stage ->
                com.example.winavf.runtime.RuntimeTransition.isStorageFailure(stage.detail()))) return;
        String message;
        try {
            var memory = new ActivityManager.MemoryInfo();
            activity.getSystemService(ActivityManager.class).getMemoryInfo(memory);
            var group = CompatibilityUpload.Group.forDevice(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT,
                    memory.totalMem, Runtime.getRuntime().availableProcessors());
            var fields = reportFields(result, group);
            if (!sharing()) return;
            message = CompatibilityUpload.send(activity.getApplicationContext(), true, result.id(), group, fields);
            try {
                uploadIndexedAvfSnapshot(result);
            } catch (Exception snapshotError) {
                Log.w("UAVF-Compat", "Indexed avf_snapshots submission skipped", snapshotError);
            }
        } catch (Exception error) {
            message = "Could not send the compatibility report";
            Log.w("UAVF-Compat", "Compatibility submission failed", error);
        }
        String notification = message;
        ui.post(() -> {
            if (!activity.isDestroyed()) { if (activity instanceof MainActivity) ((MainActivity) activity).show(notification); else Toast.makeText(activity, UiLanguage.text(notification), Toast.LENGTH_LONG).show(); }
            Log.i("UAVF-Compat", notification);
        });
    }

    private JSONObject reportFields(CompatibilityAudit.Result result, CompatibilityUpload.Group group) throws Exception {
        var fields = new JSONObject().put("schemaVersion", CompatibilityUpload.integer(CompatibilityReportSchema.VERSION))
                .put("consent", new JSONObject().put("booleanValue", true))
                .put("appVersion", CompatibilityUpload.value(bounded(appVersion.get(), 64)))
                .put("androidRelease", CompatibilityUpload.value(bounded(Build.VERSION.RELEASE, 32)))
                .put("status", CompatibilityUpload.value(result.status().name()))
                .put("testedAt", CompatibilityUpload.value(result.diagnostics().timestamp().toString()));
        var snapshot = result.snapshot();
        String inventory = snapshot.text();
        if (inventory.length() <= 131072) {
            fields.put("avfSnapshot", new JSONObject()
                    .put("hash", CompatibilityReportSchema.sha256(inventory))
                    .put("jarSha256", snapshot.jarSha256())
                    .put("moduleVersion", bounded(snapshot.moduleVersion(), 96))
                    .put("inventory", inventory));
        }
        var failure = result.apiFailure();
        if (failure != null && failure.owner.startsWith("android.system.virtual")) {
            Throwable cause = failure.getCause();
            fields.put("avfApiFailure", CompatibilityUpload.map(new JSONObject()
                    .put("class", CompatibilityUpload.value(bounded(failure.owner, 128)))
                    .put("method", CompatibilityUpload.value(bounded(failure.member, 64)))
                    .put("signature", CompatibilityUpload.value(bounded(failure.signature, 512)))
                    .put("overloads", CompatibilityUpload.value(bounded(failure.overloads, 2048)))
                    .put("exception", CompatibilityUpload.value(bounded(
                            (cause == null ? failure : cause).getClass().getName(), 128)))));
        }
        var reportChecks = new JSONObject();
        for (int index = 0; index < REPORT_CHECKS.length; index++) {
            String check = result.checks()[index];
            reportChecks.put(REPORT_CHECKS[index], CompatibilityUpload.value(
                    check.startsWith("Passed") || check.startsWith("PASS") ? "pass"
                            : check.startsWith("Failed") || check.startsWith("FAIL") || check.startsWith("TIMEOUT") ? "fail" : "not_tested"));
        }
        var stages=new JSONObject();
        var failureCodes = new java.util.StringJoiner(",");
        var failureContext = new JSONObject();
        for(var entry:new java.util.TreeMap<>(result.diagnostics().results()).entrySet()) {
            String stage = entry.getKey().name().toLowerCase(java.util.Locale.ROOT);
            var detail = entry.getValue();
            stages.put(stage, CompatibilityUpload.value(detail.status().name().toLowerCase(java.util.Locale.ROOT)));
            if (detail.status() != com.example.winavf.diagnostics.DiagnosticRun.Status.PASS
                    && detail.status() != com.example.winavf.diagnostics.DiagnosticRun.Status.NOT_TESTED
                    && detail.code().matches("[A-Z0-9_]{1,64}")) {
                failureCodes.add(stage + ":" + detail.code());
                if (!failureContext.has("stage")) {
                    failureContext.put("stage", CompatibilityUpload.value(stage));
                    failureContext.put("code", CompatibilityUpload.value(detail.code()));
                    recordFailureOrigin(failureContext, detail.detail());
                }
            }
        }
        var profile=result.profile();
        var effective=new JSONObject()
                .put("buildHash",CompatibilityUpload.value(profile.buildHash()))
                .put("runtimeHash",CompatibilityUpload.value(profile.runtimeHash()))
                .put("confidence",CompatibilityUpload.value(profile.confidence()))
                .put("memoryMiB",CompatibilityUpload.integer(profile.recommendedMemoryBytes()/(1L<<20)))
                .put("cpuCount",CompatibilityUpload.integer(profile.recommendedTopology().isEmpty()?0:1))
                .put("protectedVm",new JSONObject().put("booleanValue",false));
        if(!profile.recommendedBackend().isEmpty()) {
            effective.put("recommendedBackend",CompatibilityUpload.value(profile.recommendedBackend()))
                    .put("recommendedRenderer",CompatibilityUpload.value(profile.recommendedRenderer()))
                    .put("recommendedTransport",CompatibilityUpload.value(profile.recommendedTransport()))
                    .put("recommendedTopology",CompatibilityUpload.value(profile.recommendedTopology()));
        }
        if (failureContext.length() != 0) {
            if (result.requestedMemoryBytes() > 0)
                failureContext.put("requestedMemoryMiB", CompatibilityUpload.integer(result.requestedMemoryBytes() >> 20));
            fields.put("failureContext", CompatibilityUpload.map(failureContext));
        }
        return fields.put("checks", CompatibilityUpload.map(reportChecks))
                .put("failureCodes", CompatibilityUpload.value(failureCodes.toString()))
                .put("stages",CompatibilityUpload.map(stages))
                .put("effectiveProfile",CompatibilityUpload.map(effective))
                .put("platform",CompatibilityUpload.map(new JSONObject()
                        .put("device",CompatibilityUpload.value(bounded(Build.DEVICE,128)))
                        .put("socManufacturer",CompatibilityUpload.value(bounded(Build.SOC_MANUFACTURER,128)))
                        .put("socModel",CompatibilityUpload.value(bounded(Build.SOC_MODEL,128)))
                        .put("gpu",CompatibilityUpload.value("NOT_TESTED"))
                        .put("hostMemoryBytes",CompatibilityUpload.integer(profile.hostMemoryBytes()))
                        .put("hostCpuCount",CompatibilityUpload.integer(profile.hostCpuCount()))))
                .put("device", CompatibilityUpload.map(group.deviceFields()))
                .put("avf", CompatibilityUpload.map(new JSONObject()
                        .put("guestMemoryMiB", CompatibilityUpload.integer(result.guestMemoryBytes() / (1L << 20)))));
    }

    private static void recordFailureOrigin(JSONObject context, String detail) throws Exception {
        // Extract identifiers only. Runtime exception text can contain paths or user data.
        var exception = java.util.regex.Pattern.compile("\\b([A-Za-z][A-Za-z0-9]{0,55}(?:Exception|Error))\\b")
                .matcher(detail);
        if (exception.find()) context.put("exception", CompatibilityUpload.value(exception.group(1)));
        var operation = java.util.regex.Pattern.compile(
                "\\bandroid\\.system\\.(?:virtualmachine|virtualizationservice)\\.[A-Za-z][A-Za-z0-9$]{0,64}\\.[A-Za-z][A-Za-z0-9]{0,46}\\b")
                .matcher(detail);
        if (operation.find()) context.put("apiOperation", CompatibilityUpload.value(operation.group()));
    }

    private void uploadIndexedAvfSnapshot(CompatibilityAudit.Result result) throws Exception {
        String firstStage = "";
        String firstCode = "";
        var sections = new java.util.LinkedHashMap<String, String>();
        var stageLines = new StringBuilder();
        for (var entry : new java.util.TreeMap<>(result.diagnostics().results()).entrySet()) {
            String stageName = entry.getKey().name().toLowerCase(java.util.Locale.ROOT);
            var detail = entry.getValue();
            if (detail.status() != com.example.winavf.diagnostics.DiagnosticRun.Status.NOT_TESTED) {
                stageLines.append(stageName).append('=').append(detail.status().name())
                        .append(" code=").append(detail.code());
                if (!detail.detail().isEmpty()) stageLines.append(" detail=").append(detail.detail());
                stageLines.append('\n');
            }
            if (firstStage.isEmpty()
                    && detail.status() != com.example.winavf.diagnostics.DiagnosticRun.Status.PASS
                    && detail.status() != com.example.winavf.diagnostics.DiagnosticRun.Status.NOT_TESTED) {
                firstStage = stageName;
                firstCode = detail.code();
            }
        }
        if (stageLines.length() > 0) sections.put("avf_stages", stageLines.toString());
        var snap = result.snapshot();
        if (!snap.optionalGaps().isEmpty()) {
            sections.put("optional_api_gaps", String.join("\n", snap.optionalGaps()));
        }
        var apiFail = result.apiFailure();
        if (apiFail != null) {
            sections.put("avf_api_failure", apiFail.getMessage());
        }
        var profile = result.profile();
        int vcpuCount = profile.recommendedTopology().contains("MATCH_HOST")
                ? Runtime.getRuntime().availableProcessors()
                : (profile.recommendedTopology().isEmpty() ? 0 : 1);
        int vmRamMb = (int) Math.max(0L, Math.min(131072L,
                (result.guestMemoryBytes() > 0 ? result.guestMemoryBytes() : result.requestedMemoryBytes()) >> 20));
        String snapshotId = CompatibilityReportSchema.testId(result.diagnostics().timestamp());
        String snapHash = snap.text().length() <= 131072 ? CompatibilityReportSchema.sha256(snap.text()) : "";
        var readiness = com.example.winavf.diagnostics.ReadinessSummary.fromChecks(
                result.checks(), profile.hostMemoryBytes(), Runtime.getRuntime().availableProcessors() > 1);
        var record = com.example.winavf.diagnostics.DiagnosticReportBuilder.buildAvfSnapshot(
                snapshotId,
                bounded(appVersion.get(), 64),
                CompatibilityUpload.appVersionCode(activity.getApplicationContext()),
                "none",
                profile.recommendedRenderer().isEmpty() ? "unknown" : profile.recommendedRenderer(),
                vcpuCount,
                vmRamMb,
                result.status() == CompatibilityStatus.COMPATIBLE,
                result.status().name(),
                firstStage,
                firstCode,
                CompatibilityUpload.collectDeviceInfo(activity.getApplicationContext()),
                bounded(snap.moduleVersion(), 96),
                snapHash,
                readiness,
                sections);
        CompatibilityUpload.sendAvfSnapshot(activity.getApplicationContext(), record);
    }

    private static String bounded(String value, int length) {
        return value == null ? "" : value.substring(0, Math.min(length, value.length()));
    }
}
