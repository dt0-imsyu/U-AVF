// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Modular driver manifest (`driver-manifest.json`), INF `[SourceDisksFiles]` validator, and diff engine.
 *
 * Categorizes drivers into modular slots (`gpu`, `input`, `audio`, `network`) with explicit
 * `completeness` (`complete` | `incomplete` | `manifest_only` | `missing_pack`) and `missingFiles`
 * so OpenAVF never silently claims a driver or GPU bridge is active when compiled binaries are absent.
 */
public final class WindowsDriverManifest {
    public static final String COMPLETE = "complete";
    public static final String INCOMPLETE = "incomplete";
    public static final String MANIFEST_ONLY = "manifest_only";
    public static final String MISSING_PACK = "missing_pack";

    public record DriverModule(
            String id,
            String category, // gpu | input | audio | network
            String type,     // inf | icd | dll
            String version,
            String infPath,
            String pnpId,
            boolean requiresReboot,
            boolean toggleWithGpuAccel,
            String completeness,
            List<String> files,
            List<String> requiredFiles,
            List<String> missingFiles
    ) {}

    public record Manifest(
            int schemaVersion,
            String packId,
            String packVersion,
            String architecture,
            boolean hasCompiledSys,
            String completeness,
            List<String> requiredFiles,
            List<String> missingFiles,
            List<DriverModule> modules
    ) {
        public boolean isComplete() {
            return COMPLETE.equals(completeness);
        }

        public JSONObject toJson(WindowsWorkspaceConfig.Config cfg) {
            try {
                JSONArray arr = new JSONArray();
                for (DriverModule m : modules) {
                    JSONArray fArr = new JSONArray();
                    for (String f : m.files()) fArr.put(f);
                    JSONArray rArr = new JSONArray();
                    for (String f : m.requiredFiles()) rArr.put(f);
                    JSONArray mArr = new JSONArray();
                    for (String f : m.missingFiles()) mArr.put(f);
                    arr.put(new JSONObject()
                            .put("id", m.id())
                            .put("category", m.category())
                            .put("type", m.type())
                            .put("version", m.version())
                            .put("infPath", m.infPath())
                            .put("pnpId", m.pnpId())
                            .put("requiresReboot", m.requiresReboot())
                            .put("toggleWithGpuAccel", m.toggleWithGpuAccel())
                            .put("completeness", m.completeness())
                            .put("files", fArr)
                            .put("requiredFiles", rArr)
                            .put("missingFiles", mArr));
                }
                JSONArray allReq = new JSONArray();
                for (String f : requiredFiles) allReq.put(f);
                JSONArray allMiss = new JSONArray();
                for (String f : missingFiles) allMiss.put(f);
                return new JSONObject()
                        .put("schemaVersion", schemaVersion)
                        .put("packId", packId)
                        .put("packVersion", packVersion)
                        .put("architecture", architecture)
                        .put("hasCompiledSys", hasCompiledSys)
                        .put("completeness", completeness)
                        .put("requiredFiles", allReq)
                        .put("missingFiles", allMiss)
                        .put("gpuAccelEnabled", cfg.gpuAccelEnabled())
                        .put("audioEnabled", cfg.audioEnabled())
                        .put("networkEnabled", cfg.networkEnabled())
                        .put("displayWidth", cfg.resolutionWidth())
                        .put("displayHeight", cfg.resolutionHeight())
                        .put("displayRefreshHz", cfg.refreshHz())
                        .put("pendingDiskExpand", cfg.pendingDiskExpand())
                        .put("modules", arr);
            } catch (Exception e) {
                throw new IllegalStateException("Failed to serialize driver-manifest.json", e);
            }
        }
    }

    public record SyncDiff(
            List<DriverModule> modulesToApply,
            boolean gpuToggleChanged,
            boolean diskExpandRequested,
            boolean displayChanged,
            boolean kernelRebootExpected
    ) {
        public boolean syncNeeded() {
            return !modulesToApply.isEmpty() || gpuToggleChanged || diskExpandRequested || displayChanged;
        }
    }

    private WindowsDriverManifest() {}

    /**
     * Parses `[SourceDisksFiles]` and `CatalogFile=` from a Windows `.inf` text.
     */
    public static List<String> parseInfRequiredFiles(String infText) {
        if (infText == null || infText.isEmpty()) return Collections.emptyList();
        Set<String> required = new LinkedHashSet<>();
        String catalog = "";
        boolean inSourceDisksFiles = false;
        for (String raw : infText.split("\\r?\\n")) {
            int semi = raw.indexOf(';');
            String line = (semi >= 0 ? raw.substring(0, semi) : raw).trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                String sec = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                inSourceDisksFiles = sec.startsWith("sourcedisksfiles");
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String key = line.substring(0, eq).trim().replace("\"", "");
                String val = line.substring(eq + 1).trim().replace("\"", "");
                if ("catalogfile".equalsIgnoreCase(key) && !val.isEmpty()) {
                    catalog = val;
                } else if (inSourceDisksFiles && !key.isEmpty()) {
                    required.add(key);
                }
            }
        }
        if (!catalog.isEmpty()) required.add(catalog);
        return Collections.unmodifiableList(new ArrayList<>(required));
    }

    /**
     * Scans a `windows-driver-pack` version directory and builds a validated modular manifest
     * checking every `.inf`'s `[SourceDisksFiles]` + `CatalogFile` against actually present binaries.
     */
    public static Manifest buildFromDriverDirectory(String packVersion, File driverDir) {
        String ver = (packVersion == null || packVersion.isBlank()) ? "31.0.179.6" : packVersion.trim();
        if (driverDir == null || !driverDir.isDirectory()) {
            return new Manifest(
                    2, "windows-driver-pack", ver, "ARM64", false,
                    MISSING_PACK, Collections.emptyList(), Collections.emptyList(), Collections.emptyList()
            );
        }

        List<File> all = new ArrayList<>();
        collectFiles(driverDir, all);
        all.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));

        Map<String, File> byLowerName = new LinkedHashMap<>();
        List<File> infFiles = new ArrayList<>();
        List<String> icdFiles = new ArrayList<>();
        List<String> dllFiles = new ArrayList<>();
        boolean hasSys = false;

        for (File f : all) {
            String lower = f.getName().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".md") || lower.endsWith(".py") || lower.equals("driver-manifest.json")
                    || lower.equals("component-meta.json")) {
                continue;
            }
            byLowerName.put(lower, f);
            String rel = "drivers/" + f.getName();
            if (lower.endsWith(".inf")) {
                infFiles.add(f);
            } else if (lower.endsWith(".sys")) {
                hasSys = true;
            } else if (lower.contains("vulkan") || lower.contains("icd")) {
                icdFiles.add(rel);
            } else if (lower.endsWith(".dll") || lower.equals("dxvk.conf")) {
                dllFiles.add(rel);
            }
        }

        List<DriverModule> modules = new ArrayList<>();
        Set<String> allRequired = new LinkedHashSet<>();
        Set<String> allMissing = new LinkedHashSet<>();
        int totalPresentRequired = 0;

        for (File inf : infFiles) {
            String infName = inf.getName();
            String infLower = infName.toLowerCase(Locale.ROOT);
            String infRel = "drivers/" + infName;
            String text = "";
            try {
                text = new String(Files.readAllBytes(inf.toPath()), StandardCharsets.UTF_8);
            } catch (IOException ignored) {}

            List<String> req = parseInfRequiredFiles(text);
            List<String> present = new ArrayList<>();
            present.add(infRel);
            List<String> missing = new ArrayList<>();
            boolean modHasSys = false;

            for (String reqFile : req) {
                allRequired.add(reqFile);
                File found = byLowerName.get(reqFile.toLowerCase(Locale.ROOT));
                if (found != null && found.length() > 0) {
                    present.add("drivers/" + found.getName());
                    totalPresentRequired++;
                    if (reqFile.toLowerCase(Locale.ROOT).endsWith(".sys")) modHasSys = true;
                } else {
                    missing.add(reqFile);
                    allMissing.add(reqFile);
                }
            }

            String category = classifyInfCategory(infLower);
            String pnpId = "gpu".equals(category) ? "ACPI\\UAV0001" : "";
            String modCompleteness = req.isEmpty()
                    ? MANIFEST_ONLY
                    : missing.isEmpty()
                            ? COMPLETE
                            : (present.size() <= 1 ? MANIFEST_ONLY : INCOMPLETE);
            String stem = infName.contains(".") ? infName.substring(0, infName.lastIndexOf('.')) : infName;
            modules.add(new DriverModule(
                    category + "-" + stem.toLowerCase(Locale.ROOT),
                    category,
                    "inf",
                    ver,
                    infRel,
                    pnpId,
                    modHasSys,
                    "gpu".equals(category),
                    modCompleteness,
                    Collections.unmodifiableList(present),
                    req,
                    Collections.unmodifiableList(missing)
            ));
        }

        if (!icdFiles.isEmpty()) {
            modules.add(new DriverModule(
                    "gpu-vulkan-icd", "gpu", "icd", ver, "", "",
                    false, true, COMPLETE,
                    Collections.unmodifiableList(icdFiles),
                    Collections.emptyList(), Collections.emptyList()
            ));
        }
        if (!dllFiles.isEmpty()) {
            modules.add(new DriverModule(
                    "gpu-dxvk-runtime", "gpu", "dll", ver, "", "",
                    false, true, COMPLETE,
                    Collections.unmodifiableList(dllFiles),
                    Collections.emptyList(), Collections.emptyList()
            ));
        }

        String packCompleteness;
        if (allRequired.isEmpty()) {
            packCompleteness = (icdFiles.isEmpty() && dllFiles.isEmpty()) ? MANIFEST_ONLY : COMPLETE;
        } else if (allMissing.isEmpty()) {
            packCompleteness = COMPLETE;
        } else if (totalPresentRequired == 0) {
            packCompleteness = MANIFEST_ONLY;
        } else {
            packCompleteness = INCOMPLETE;
        }

        return new Manifest(
                2,
                "windows-driver-pack",
                ver,
                "ARM64",
                hasSys,
                packCompleteness,
                Collections.unmodifiableList(new ArrayList<>(allRequired)),
                Collections.unmodifiableList(new ArrayList<>(allMissing)),
                Collections.unmodifiableList(modules)
        );
    }

    private static String classifyInfCategory(String infLower) {
        if (infLower.contains("vhf") || infLower.contains("hid") || infLower.contains("input")) return "input";
        if (infLower.contains("snd") || infLower.contains("audio")) return "audio";
        if (infLower.contains("net") || infLower.contains("kvm")) return "network";
        return "gpu";
    }

    /** Computes what needs to be synchronized into the guest on next VM launch. */
    public static SyncDiff diff(Manifest target, WindowsWorkspaceConfig.Config cfg) {
        List<DriverModule> toApply = new ArrayList<>();
        boolean reboot = false;
        Map<String, String> applied = cfg.appliedModules();
        for (DriverModule mod : target.modules()) {
            String cur = applied.getOrDefault(mod.id(), "");
            if (!mod.version().equals(cur)) {
                toApply.add(mod);
                if (mod.requiresReboot()) reboot = true;
            }
        }
        return new SyncDiff(
                Collections.unmodifiableList(toApply),
                cfg.gpuToggleChanged(),
                cfg.pendingDiskExpand(),
                cfg.displayChanged(),
                reboot
        );
    }

    /** Parses a guest `SYNC-REPORT.JSON` written by `openavf-driver-sync.ps1`. */
    public static WindowsWorkspaceConfig.Config applyGuestReport(
            WindowsWorkspaceConfig.Config cfg,
            String rawReportJson
    ) {
        try {
            JSONObject o = new JSONObject(rawReportJson);
            String ver = o.optString("packVersion", cfg.appliedDriverVersion());
            boolean appliedGpu = o.optBoolean("gpuAccelEnabled", cfg.gpuAccelEnabled());
            boolean expanded = o.optBoolean("diskExpanded", false);
            int w = o.optInt("displayWidth", cfg.resolutionWidth());
            int h = o.optInt("displayHeight", cfg.resolutionHeight());
            int hz = o.optInt("displayRefreshHz", cfg.refreshHz());
            String completeness = o.optString("completeness", "");
            int pnpExit = o.optInt("pnputilExitCode", 0);
            Map<String, String> mods = new LinkedHashMap<>(cfg.appliedModules());
            JSONObject mObj = o.optJSONObject("modules");
            if (mObj != null) {
                for (var it = mObj.keys(); it.hasNext(); ) {
                    String k = it.next();
                    mods.put(k, mObj.optString(k, ""));
                }
            }
            JSONArray errs = o.optJSONArray("errors");
            JSONArray miss = o.optJSONArray("missingFiles");
            String status;
            if (errs != null && errs.length() > 0) {
                status = "error:" + errs.optString(0, "sync_failed");
            } else if (MANIFEST_ONLY.equals(completeness) || INCOMPLETE.equals(completeness)
                    || (miss != null && miss.length() > 0)) {
                status = completeness.isEmpty() ? MANIFEST_ONLY : completeness;
            } else if (pnpExit != 0 && pnpExit != 3010) {
                status = "pnputil_exit_" + pnpExit;
            } else {
                status = "ok";
            }
            String logTail = o.optString("logTail", rawReportJson);
            return cfg.withAppliedSync(ver, mods, appliedGpu, expanded, w, h, hz, status, logTail);
        } catch (Exception ignored) {
            return cfg;
        }
    }

    private static void collectFiles(File dir, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) collectFiles(f, out);
            else if (f.isFile()) out.add(f);
        }
    }
}
