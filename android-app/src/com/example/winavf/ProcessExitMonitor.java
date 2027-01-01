// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import com.example.winavf.diagnostics.DiagnosticReportBuilder;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Inspects Android ApplicationExitInfo (`getHistoricalProcessExitReasons`) to detect
 * LMKD / low-memory kills (`REASON_LOW_MEMORY`) and `:mavk` GPU bridge native crashes.
 */
final class ProcessExitMonitor {
    private static final String TAG = "OpenAVF-Exit";
    private static final String PREFS = "openavf_exit_monitor";
    private static final String LAST_SEEN_TS = "last_exit_timestamp";
    private static final int MAX_TRACE_BYTES = 8192;

    record Summary(String headline, String detailLog, boolean isLmkd, boolean isMavkCrash, long timestampMs) {
        boolean isNotable() { return isLmkd || isMavkCrash; }
    }

    private ProcessExitMonitor() {}

    static Summary collectRecent(Context context) {
        try {
            ActivityManager am = context.getSystemService(ActivityManager.class);
            if (am == null) return new Summary("none", "", false, false, 0L);
            List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 8);
            if (exits == null || exits.isEmpty()) return new Summary("none", "", false, false, 0L);

            StringBuilder log = new StringBuilder();
            String topHeadline = "none";
            boolean foundLmkd = false;
            boolean foundMavkCrash = false;
            long topTs = 0L;

            for (ApplicationExitInfo info : exits) {
                int reason = info.getReason();
                String reasonName = reasonName(reason);
                String proc = shortProcessName(context.getPackageName(), info.getProcessName());
                long pssMb = info.getPss() / 1024L;
                long rssMb = info.getRss() / 1024L;
                long ts = info.getTimestamp();
                String desc = info.getDescription() == null ? "" : info.getDescription();

                boolean lmkd = reason == ApplicationExitInfo.REASON_LOW_MEMORY
                        || reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
                        || desc.toLowerCase(Locale.ROOT).contains("lmk");
                boolean mavk = proc.endsWith(":mavk")
                        && (reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                        || reason == ApplicationExitInfo.REASON_CRASH
                        || reason == ApplicationExitInfo.REASON_SIGNALED
                        || lmkd);

                String line = String.format(Locale.ROOT,
                        "%s|proc=%s|status=%d|pss=%dMB|rss=%dMB|ts=%s|desc=%s",
                        reasonName, proc, info.getStatus(), pssMb, rssMb,
                        Instant.ofEpochMilli(ts), desc);
                log.append(line).append('\n');

                if (topTs == 0L || (lmkd && !foundLmkd) || (mavk && !foundMavkCrash)) {
                    if (lmkd || mavk || "none".equals(topHeadline)) {
                        topHeadline = String.format(Locale.ROOT, "%s|proc=%s|pss=%dMB|rss=%dMB",
                                reasonName, proc, pssMb, rssMb);
                        topTs = Math.max(topTs, ts);
                    }
                }
                if (lmkd) foundLmkd = true;
                if (mavk) foundMavkCrash = true;

                if (mavk || reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR) {
                    String trace = readTraceSnippet(info);
                    if (!trace.isEmpty()) log.append(trace).append('\n');
                }
            }
            return new Summary(topHeadline, log.toString().trim(), foundLmkd, foundMavkCrash, topTs);
        } catch (Throwable error) {
            Log.w(TAG, "Failed to read historical process exit reasons", error);
            return new Summary("unavailable", "", false, false, 0L);
        }
    }

    /**
     * Checks whether the previous process exit was an LMKD kill or `:mavk` crash and,
     * if unseen, records it locally and (when telemetry consent is enabled) submits a
     * compact diagnostic report to `diagnostic_reports`.
     */
    static void checkPreviousExitAsync(
            Context context,
            boolean sharingEnabled,
            String lastGuestOs,
            String lastGraphicsProfile,
            int lastVcpuCount,
            int lastVmRamMb,
            RuntimeDiagnostics diagnostics) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            Summary summary = collectRecent(app);
            if (!summary.isNotable() || summary.timestampMs() <= 0L) return;
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long prevTs = prefs.getLong(LAST_SEEN_TS, 0L);
            if (summary.timestampMs() <= prevTs) return;
            prefs.edit().putLong(LAST_SEEN_TS, summary.timestampMs()).apply();

            if (diagnostics != null) {
                diagnostics.append(
                        summary.isMavkCrash() ? "Mavk" : "Process",
                        "Ошибка",
                        "Previous exit: " + summary.headline());
            }
            if (!sharingEnabled) return;
            try {
                String reportId = CompatibilityReportSchema.testId(Instant.now());
                var device = CompatibilityUpload.collectDeviceInfo(app);
                boolean isWin = lastGuestOs != null && lastGuestOs.toLowerCase(Locale.ROOT).contains("win");
                String mavkTail = CompatibilityUpload.readMavkReportTail(app);
                String crosvmTail = CompatibilityUpload.readCrosvmLogTail(app, isWin);
                String displayTail = CompatibilityUpload.readDisplayLogTail(app, isWin);
                var report = DiagnosticReportBuilder.buildRuntimeReport(
                        reportId,
                        CompatibilityAudit.appVersion(app),
                        CompatibilityUpload.appVersionCode(app),
                        lastGuestOs,
                        lastGraphicsProfile,
                        lastVcpuCount,
                        lastVmRamMb,
                        "RUNTIME",
                        summary.isLmkd() ? "Process killed by Android LMKD (REASON_LOW_MEMORY)" : "Mavk GPU bridge crashed",
                        summary.detailLog(),
                        "",
                        mavkTail,
                        crosvmTail,
                        displayTail,
                        Set.of(summary.isLmkd() ? "LMKD kill detected" : "Mavk crash detected"),
                        device);
                CompatibilityUpload.sendDiagnosticReport(app, report);
            } catch (Exception error) {
                Log.w(TAG, "Failed to report previous process exit", error);
            }
        }, "OpenAVF-ExitMonitor").start();
    }

    private static String shortProcessName(String pkg, String proc) {
        if (proc == null || proc.isEmpty()) return "main";
        if (proc.equals(pkg)) return "main";
        if (proc.startsWith(pkg)) return proc.substring(pkg.length());
        return proc;
    }

    private static String readTraceSnippet(ApplicationExitInfo info) {
        try (InputStream in = info.getTraceInputStream()) {
            if (in == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0 && out.size() < MAX_TRACE_BYTES) {
                int take = Math.min(n, MAX_TRACE_BYTES - out.size());
                out.write(buf, 0, take);
            }
            return out.toString(StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String reasonName(int reason) {
        return switch (reason) {
            case ApplicationExitInfo.REASON_ANR -> "REASON_ANR";
            case ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH";
            case ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "REASON_DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "REASON_EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_EXIT_SELF -> "REASON_EXIT_SELF";
            case ApplicationExitInfo.REASON_FREEZER -> "REASON_FREEZER";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "REASON_INITIALIZATION_FAILURE";
            case ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY";
            case ApplicationExitInfo.REASON_OTHER -> "REASON_OTHER";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "REASON_PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED";
            case ApplicationExitInfo.REASON_USER_REQUESTED -> "REASON_USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED -> "REASON_USER_STOPPED";
            default -> "REASON_" + reason;
        };
    }
}
