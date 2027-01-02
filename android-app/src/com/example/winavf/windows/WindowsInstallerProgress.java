// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for real live WinPE installation progress (`S:\UAVF\PROGRESS.LOG` and
 * `S:\UAVF\CONSOLE.LOG`), extracting structured stages, exact `DISM /Apply-Image` percentage,
 * errors, and console lines for the 120 Hz dot-matrix installer overlay.
 */
public final class WindowsInstallerProgress {
    private static final Pattern STAGE_PATTERN = Pattern.compile(
            "@@OPENAVF:STAGE=([A-Z0-9_]+)(?::CODE=(\\d+))?(?::PCT=(\\d+))?(?::DETAIL=(.*))?$");
    private static final Pattern DISM_PCT_PATTERN = Pattern.compile("(\\d{1,3}\\.\\d)%");

    public record Snapshot(
            String stageKey,
            int overallPercent,
            float dismPercent,
            String detail,
            String errorMessage,
            boolean winpeCompleted,
            List<String> consoleLines
    ) {
        public static final Snapshot IDLE = new Snapshot("IDLE", 0, -1f, "", "", false, Collections.emptyList());
    }

    private WindowsInstallerProgress() {}

    /**
     * Parses live contents of `PROGRESS.LOG` and `CONSOLE.LOG` read from the `WINSETUP` FAT32 volume.
     * Overall percent mapping:
     *   0..22%  = Host ISO inspection, WIM split & sparse disk creation
     *  22..28%  = AVF / UEFI / WinPE kernel boot
     *  28..32%  = DiskPart partitioning
     *  32..82%  = Real `DISM /Apply-Image` (`0.0%..100.0%`)
     *  82..88%  = `BASE.CMD` (VirtIO storage, vsock, display broker)
     *  88..93%  = `openavf-driver-sync` SYSTEM task staging
     *  93..96%  = `BOOTPREP.CMD` (UEFI BCD)
     *  96..100% = First Windows boot -> desktop
     */
    public static Snapshot parse(String progressLog, String consoleLog, int floorPercent) {
        String stage = "BOOT";
        int pct = Math.max(0, floorPercent);
        String detail = "";
        String error = "";
        boolean winpeDone = false;

        if (progressLog != null && !progressLog.isEmpty()) {
            for (String rawLine : progressLog.split("\\r?\\n")) {
                String line = rawLine.trim();
                Matcher m = STAGE_PATTERN.matcher(line);
                if (!m.find()) continue;
                String st = m.group(1);
                String codeStr = m.group(2);
                String pctStr = m.group(3);
                String det = m.group(4) != null ? m.group(4).trim() : "";

                if ("ERROR".equals(st)) {
                    stage = "ERROR";
                    error = det.isEmpty() ? ("WinPE error " + (codeStr != null ? codeStr : "")) : det;
                    detail = error;
                } else {
                    stage = st;
                    detail = det;
                    int mapped = switch (st) {
                        case "INIT" -> 26;
                        case "PARTITION" -> 30;
                        case "DISM" -> 32;
                        case "DRIVERS" -> 83;
                        case "SYNC_TASK" -> 89;
                        case "BOOT" -> 94;
                        case "WINPE_DONE" -> {
                            winpeDone = true;
                            yield 96;
                        }
                        default -> pctStr != null ? parseIntSafe(pctStr, pct) : pct;
                    };
                    pct = Math.max(pct, mapped);
                }
            }
        }

        float dismPct = -1f;
        List<String> lines = new ArrayList<>();
        if (consoleLog != null && !consoleLog.isEmpty()) {
            // DISM updates progress lines using carriage return '\r' — split on both \r and \n!
            String[] parts = consoleLog.split("[\\r\\n]+");
            for (String raw : parts) {
                String clean = raw.trim();
                if (clean.isEmpty()) continue;
                Matcher dm = DISM_PCT_PATTERN.matcher(clean);
                while (dm.find()) {
                    try {
                        float val = Float.parseFloat(dm.group(1));
                        if (val >= 0f && val <= 100f) dismPct = Math.max(dismPct, val);
                    } catch (NumberFormatException ignored) {}
                }
                lines.add(clean);
            }
        }

        if (dismPct >= 0f && ("DISM".equals(stage) || "PARTITION".equals(stage) || "BOOT".equals(stage))) {
            stage = "DISM";
            int dismMapped = 32 + Math.round((dismPct / 100f) * 50f); // 32% .. 82%
            pct = Math.max(pct, Math.min(82, dismMapped));
            detail = String.format(Locale.US, "DISM /Apply-Image · %.1f%%", dismPct);
        }

        if (lines.size() > 140) {
            lines = new ArrayList<>(lines.subList(lines.size() - 140, lines.size()));
        }

        return new Snapshot(
                stage,
                Math.max(0, Math.min(100, pct)),
                dismPct,
                detail,
                error,
                winpeDone,
                Collections.unmodifiableList(lines)
        );
    }

    private static int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception ignored) { return fallback; }
    }
}
