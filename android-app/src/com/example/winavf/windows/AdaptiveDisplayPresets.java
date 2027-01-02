// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates adaptive Windows guest display resolution presets matching the real physical aspect
 * ratio of the host Android device (16:10, 16:9, 19.5:9, 20:9, 21:9, 4:3, 3:2, etc.), plus
 * standard 16:9 fallback presets, refresh-rate choices (60 / 120 Hz), and safe RAM presets.
 */
public final class AdaptiveDisplayPresets {
    public record ResolutionPreset(
            int width,
            int height,
            String aspectLabel,
            boolean isNative
    ) {
        public String label() {
            return width + "×" + height;
        }

        public String displayLabel() {
            return isNative ? (label() + " (" + aspectLabel + ")") : label();
        }
    }

    public record DisplayCapabilities(
            int longSidePx,
            int shortSidePx,
            float maxRefreshHz,
            String aspectLabel,
            List<ResolutionPreset> presets,
            List<Integer> refreshRates
    ) {
        public ResolutionPreset defaultPreset() {
            // Prefer ~1920px wide preset for crisp text + smooth 120 Hz performance, else first preset.
            for (ResolutionPreset p : presets) {
                if (p.width() >= 1800 && p.width() <= 2000 && !p.isNative()) return p;
            }
            for (ResolutionPreset p : presets) {
                if (p.width() >= 1600 && p.width() <= 2048) return p;
            }
            return presets.isEmpty() ? new ResolutionPreset(1920, 1080, "16:9", false) : presets.get(0);
        }

        public int defaultRefreshHz() {
            return refreshRates.contains(120) ? 120 : 60;
        }
    }

    private AdaptiveDisplayPresets() {}

    /**
     * Builds adaptive landscape resolution presets for any device display dimensions `(w, h)` and
     * maximum supported refresh rate `maxHz`. All widths and heights are aligned to multiples of 8
     * for hardware H.264 / Vulkan AHB compatibility.
     */
    public static DisplayCapabilities compute(int rawWidthPx, int rawHeightPx, float maxRefreshHz) {
        int longSide = Math.max(rawWidthPx, rawHeightPx);
        int shortSide = Math.min(rawWidthPx, rawHeightPx);
        if (longSide < 640 || shortSide < 360) {
            longSide = 1920;
            shortSide = 1080;
        }
        double ratio = (double) longSide / (double) shortSide;
        String aspect = classifyAspect(ratio);

        Map<String, ResolutionPreset> unique = new LinkedHashMap<>();

        // 1. Native aspect-matched preset (capped at 2560px long side for guest GPU/encoder budget).
        int natW = align8(Math.min(longSide, 2560));
        int natH = align8((int) Math.round(natW / ratio));
        addPreset(unique, natW, natH, aspect, true);

        // 2. Adaptive scaled presets preserving the EXACT device aspect ratio.
        int[] targetWidths = (ratio < 1.45)
                ? new int[]{2048, 1600, 1440, 1280, 1024} // 4:3 / 3:2 tablets & foldables
                : new int[]{2240, 1920, 1600, 1280};      // 16:10, 16:9, 19.5:9, 20:9, 21:9
        for (int tw : targetWidths) {
            if (tw >= natW - 64) continue;
            int w = align8(tw);
            int h = align8((int) Math.round(w / ratio));
            if (w >= 1024 && h >= 576) {
                addPreset(unique, w, h, aspect, false);
            }
        }

        // 3. Always include standard 16:9 fallback options (for external displays / game compatibility)
        //    if the device itself isn't already ~16:9.
        if (Math.abs(ratio - (16.0 / 9.0)) > 0.04) {
            addPreset(unique, 1920, 1080, "16:9", false);
            addPreset(unique, 1280, 720, "16:9", false);
        }

        List<Integer> hz = new ArrayList<>();
        hz.add(60);
        if (maxRefreshHz >= 110f) {
            hz.add(120);
        }

        return new DisplayCapabilities(
                longSide,
                shortSide,
                maxRefreshHz,
                aspect,
                Collections.unmodifiableList(new ArrayList<>(unique.values())),
                Collections.unmodifiableList(hz)
        );
    }

    /** Computes safe dynamic Windows guest RAM presets (in GiB) from total physical device RAM. */
    public static List<Integer> safeRamPresetsGib(long totalDeviceRamBytes) {
        double totalGib = totalDeviceRamBytes / (1024.0 * 1024.0 * 1024.0);
        if (totalGib >= 15.0) return List.of(4, 6, 8);
        if (totalGib >= 11.0) return List.of(4, 6, 8);
        if (totalGib >= 7.5) return List.of(4, 5, 6);
        return List.of(3, 4);
    }

    /** Default safe Windows RAM (GiB) leaving healthy Android host headroom to prevent lmkd kills. */
    public static int defaultRamGib(long totalDeviceRamBytes) {
        double totalGib = totalDeviceRamBytes / (1024.0 * 1024.0 * 1024.0);
        if (totalGib >= 11.0) return 6;
        return 4;
    }

    public static String classifyAspect(double ratio) {
        record NamedAspect(double r, String label) {}
        NamedAspect[] known = {
                new NamedAspect(4.0 / 3.0, "4:3"),
                new NamedAspect(3.0 / 2.0, "3:2"),
                new NamedAspect(16.0 / 10.0, "16:10"),
                new NamedAspect(16.0 / 9.0, "16:9"),
                new NamedAspect(18.0 / 9.0, "18:9"),
                new NamedAspect(19.5 / 9.0, "19.5:9"),
                new NamedAspect(20.0 / 9.0, "20:9"),
                new NamedAspect(21.0 / 9.0, "21:9"),
        };
        for (NamedAspect a : known) {
            if (Math.abs(ratio - a.r()) <= 0.045) return a.label();
        }
        return String.format(Locale.US, "%.1f:1", ratio);
    }

    private static void addPreset(Map<String, ResolutionPreset> map, int w, int h, String aspect, boolean isNative) {
        String key = w + "x" + h;
        if (!map.containsKey(key)) {
            map.put(key, new ResolutionPreset(w, h, aspect, isNative));
        }
    }

    private static int align8(int v) {
        return Math.max(8, (v + 4) / 8 * 8);
    }
}
