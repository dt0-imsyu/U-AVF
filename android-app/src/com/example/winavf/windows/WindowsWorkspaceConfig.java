// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Persistent configuration and driver-sync state for a Windows 11 ARM64 workspace.
 * Stored as `<filesDir>/windows-workspace-config.json`.
 */
public final class WindowsWorkspaceConfig {
    public static final String FILE_NAME = "windows-workspace-config.json";
    public static final List<Integer> DISK_SIZE_OPTIONS_GIB = List.of(28, 32, 48, 64, 128);

    public record Config(
            String workspaceName,
            String isoDisplayName,
            int wimIndex,
            String editionName,
            String language,
            String targetDriverVersion,
            String appliedDriverVersion,
            Map<String, String> appliedModules,
            int resolutionWidth,
            int resolutionHeight,
            int refreshHz,
            int diskSizeGib,
            boolean pendingDiskExpand,
            int ramGib,
            boolean gpuAccelEnabled,
            boolean appliedGpuAccelEnabled,
            int syncedDisplayWidth,
            int syncedDisplayHeight,
            int syncedRefreshHz,
            String lastSyncStatus,
            long lastSyncTimestampMs,
            boolean audioEnabled,
            boolean networkEnabled,
            boolean mouseCaptureEnabled,
            boolean captureHotkeysEnabled,
            String lastSyncLog,
            boolean oneCpu
    ) {
        public static Config defaults() {
            return new Config(
                    "Windows 11",
                    "",
                    3,
                    "Windows 11 Pro",
                    "en-US",
                    "",
                    "",
                    Collections.emptyMap(),
                    1920,
                    1200,
                    120,
                    32,
                    false,
                    6,
                    true,
                    true,
                    0,
                    0,
                    0,
                    "",
                    0L,
                    true,
                    true,
                    false,
                    true,
                    "",
                    false
            );
        }

        public String resolutionLabel() {
            return resolutionWidth + "×" + resolutionHeight;
        }

        public boolean driverVersionChanged() {
            return !targetDriverVersion.isEmpty() && !targetDriverVersion.equals(appliedDriverVersion);
        }

        public boolean gpuToggleChanged() {
            return gpuAccelEnabled != appliedGpuAccelEnabled;
        }

        public boolean displayChanged() {
            return syncedDisplayWidth != resolutionWidth
                    || syncedDisplayHeight != resolutionHeight
                    || syncedRefreshHz != refreshHz;
        }

        public boolean needsDriverSync() {
            return driverVersionChanged() || gpuToggleChanged() || pendingDiskExpand || displayChanged();
        }

        public Config withDiskSize(int newGib, boolean pendingExpand) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    newGib, pendingExpand, ramGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, oneCpu
            );
        }

        public Config withTargetDriverVersion(String version) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    version == null ? "" : version.trim(), appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib, pendingDiskExpand, ramGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, oneCpu
            );
        }

        public Config withGpuAccel(boolean enabled) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib, pendingDiskExpand, ramGib,
                    enabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, oneCpu
            );
        }

        public Config withDisplay(int width, int height, int hz) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    width, height, hz,
                    diskSizeGib, pendingDiskExpand, ramGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, oneCpu
            );
        }

        public Config withRam(int newRamGib) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib, pendingDiskExpand, newRamGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, oneCpu
            );
        }

        public Config withOneCpu(boolean singleCore) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib, pendingDiskExpand, ramGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled, lastSyncLog, singleCore
            );
        }

        public Config withDevices(boolean audio, boolean network, boolean mouseCapture, boolean captureHotkeys) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion, appliedDriverVersion, appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib, pendingDiskExpand, ramGib,
                    gpuAccelEnabled, appliedGpuAccelEnabled,
                    syncedDisplayWidth, syncedDisplayHeight, syncedRefreshHz,
                    lastSyncStatus, lastSyncTimestampMs,
                    audio, network, mouseCapture, captureHotkeys, lastSyncLog, oneCpu
            );
        }

        public Config withAppliedSync(
                String driverVer,
                Map<String, String> modules,
                boolean appliedGpu,
                boolean expandedDisk,
                int dispW,
                int dispH,
                int dispHz,
                String status
        ) {
            return withAppliedSync(driverVer, modules, appliedGpu, expandedDisk, dispW, dispH, dispHz, status, lastSyncLog);
        }

        public Config withAppliedSync(
                String driverVer,
                Map<String, String> modules,
                boolean appliedGpu,
                boolean expandedDisk,
                int dispW,
                int dispH,
                int dispHz,
                String status,
                String syncLog
        ) {
            return new Config(
                    workspaceName, isoDisplayName, wimIndex, editionName, language,
                    targetDriverVersion,
                    driverVer != null && !driverVer.isEmpty() ? driverVer : appliedDriverVersion,
                    modules != null ? Collections.unmodifiableMap(new LinkedHashMap<>(modules)) : appliedModules,
                    resolutionWidth, resolutionHeight, refreshHz,
                    diskSizeGib,
                    expandedDisk ? false : pendingDiskExpand,
                    ramGib,
                    gpuAccelEnabled, appliedGpu,
                    dispW > 0 ? dispW : syncedDisplayWidth,
                    dispH > 0 ? dispH : syncedDisplayHeight,
                    dispHz > 0 ? dispHz : syncedRefreshHz,
                    status == null ? "" : status,
                    System.currentTimeMillis(),
                    audioEnabled, networkEnabled, mouseCaptureEnabled, captureHotkeysEnabled,
                    syncLog == null ? "" : syncLog,
                    oneCpu
            );
        }
    }

    private WindowsWorkspaceConfig() {}

    public static File file(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    public static int safeRamGib(int requestedGib, long totalHostRamBytes) {
        int clampedReq = Math.max(4, requestedGib);
        if (totalHostRamBytes <= 0L) return Math.min(clampedReq, 6);
        long hostGib = totalHostRamBytes / (1L << 30);
        int safeMax;
        if (hostGib <= 8L) {
            safeMax = 4;
        } else if (hostGib <= 12L) {
            safeMax = 6;
        } else {
            safeMax = (int) Math.min(12L, Math.max(6L, hostGib / 2L));
        }
        return Math.max(4, Math.min(clampedReq, safeMax));
    }

    public static Config load(File filesDir) {
        File f = file(filesDir);
        if (!f.isFile()) return Config.defaults();
        try {
            return fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return Config.defaults();
        }
    }

    public static void save(File filesDir, Config config) throws IOException {
        filesDir.mkdirs();
        Files.write(file(filesDir).toPath(), toJson(config).getBytes(StandardCharsets.UTF_8));
    }

    public static String toJson(Config c) {
        try {
            JSONObject mods = new JSONObject();
            for (var e : c.appliedModules().entrySet()) {
                mods.put(e.getKey(), e.getValue());
            }
            return new JSONObject()
                    .put("workspaceName", c.workspaceName())
                    .put("isoDisplayName", c.isoDisplayName())
                    .put("wimIndex", c.wimIndex())
                    .put("editionName", c.editionName())
                    .put("language", c.language())
                    .put("targetDriverVersion", c.targetDriverVersion())
                    .put("appliedDriverVersion", c.appliedDriverVersion())
                    .put("appliedModules", mods)
                    .put("resolutionWidth", c.resolutionWidth())
                    .put("resolutionHeight", c.resolutionHeight())
                    .put("refreshHz", c.refreshHz())
                    .put("diskSizeGib", c.diskSizeGib())
                    .put("pendingDiskExpand", c.pendingDiskExpand())
                    .put("ramGib", c.ramGib())
                    .put("gpuAccelEnabled", c.gpuAccelEnabled())
                    .put("appliedGpuAccelEnabled", c.appliedGpuAccelEnabled())
                    .put("syncedDisplayWidth", c.syncedDisplayWidth())
                    .put("syncedDisplayHeight", c.syncedDisplayHeight())
                    .put("syncedRefreshHz", c.syncedRefreshHz())
                    .put("lastSyncStatus", c.lastSyncStatus())
                    .put("lastSyncTimestampMs", c.lastSyncTimestampMs())
                    .put("audioEnabled", c.audioEnabled())
                    .put("networkEnabled", c.networkEnabled())
                    .put("mouseCaptureEnabled", c.mouseCaptureEnabled())
                    .put("captureHotkeysEnabled", c.captureHotkeysEnabled())
                    .put("lastSyncLog", c.lastSyncLog())
                    .put("oneCpu", c.oneCpu())
                    .toString(2);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize WindowsWorkspaceConfig", e);
        }
    }

    public static Config fromJson(String raw) {
        Config d = Config.defaults();
        try {
            JSONObject o = new JSONObject(raw);
            Map<String, String> mods = new LinkedHashMap<>();
            JSONObject mObj = o.optJSONObject("appliedModules");
            if (mObj != null) {
                for (Iterator<String> it = mObj.keys(); it.hasNext(); ) {
                    String k = it.next();
                    mods.put(k, mObj.optString(k, ""));
                }
            }
            return new Config(
                    o.optString("workspaceName", d.workspaceName()),
                    o.optString("isoDisplayName", d.isoDisplayName()),
                    Math.max(1, o.optInt("wimIndex", d.wimIndex())),
                    o.optString("editionName", d.editionName()),
                    o.optString("language", d.language()),
                    o.optString("targetDriverVersion", d.targetDriverVersion()),
                    o.optString("appliedDriverVersion", d.appliedDriverVersion()),
                    Collections.unmodifiableMap(mods),
                    Math.max(640, o.optInt("resolutionWidth", d.resolutionWidth())),
                    Math.max(480, o.optInt("resolutionHeight", d.resolutionHeight())),
                    o.optInt("refreshHz", d.refreshHz()) >= 90 ? 120 : 60,
                    Math.max(24, o.optInt("diskSizeGib", d.diskSizeGib())),
                    o.optBoolean("pendingDiskExpand", false),
                    Math.max(3, o.optInt("ramGib", d.ramGib())),
                    o.optBoolean("gpuAccelEnabled", true),
                    o.optBoolean("appliedGpuAccelEnabled", o.optBoolean("gpuAccelEnabled", true)),
                    o.optInt("syncedDisplayWidth", 0),
                    o.optInt("syncedDisplayHeight", 0),
                    o.optInt("syncedRefreshHz", 0),
                    o.optString("lastSyncStatus", ""),
                    o.optLong("lastSyncTimestampMs", 0L),
                    o.optBoolean("audioEnabled", true),
                    o.optBoolean("networkEnabled", true),
                    o.optBoolean("mouseCaptureEnabled", false),
                    o.optBoolean("captureHotkeysEnabled", true),
                    o.optString("lastSyncLog", ""),
                    o.optBoolean("oneCpu", false)
            );
        } catch (Exception ignored) {
            return d;
        }
    }
}
