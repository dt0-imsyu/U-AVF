// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Intent;
import android.content.SharedPreferences;
import com.example.winavf.storage.UbuntuLiveMedia;

/** Explicit policy, independent of renderer marketing names and display transport. */
public final class GraphicsProfile {
    static final String PREFERENCE = "linux_graphics_profile";
    public enum Mode { BASELINE, HEADLESS, PLATFORM_2D, SOFTWARE_X11, VIRGL, MAVK }
    record Effective(Mode mode, String backend, String guestRenderer, String transport,
                     boolean display, boolean gpu, String conflicts) {
        String descriptor() {
            return "mode=" + mode + ",backend=" + backend + ",guestRenderer=" + guestRenderer
                    + ",transport=" + transport + ",display=" + display + ",gpuConfig=" + gpu
                    + ",conflicts=" + conflicts;
        }
    }
    private GraphicsProfile() {}

    static void requireInstalledSupport(Mode mode) {
        if (mode == Mode.SOFTWARE_X11) {
            throw new IllegalStateException("Software X11 is currently available only for temporary Ubuntu Live; "
                    + "installed runtime support is not provisioned. No installed media was changed.");
        }
    }

    static UbuntuLiveMedia.Profile liveMedia(Mode mode, boolean gfxstream, boolean virgl,
                                             boolean linuxFirstGpu, boolean linuxFirstVirgl,
                                             boolean encoded) {
        // Guest media and AVF renderer configuration are independent choices.
        if (mode == Mode.BASELINE) {
            return UbuntuLiveMedia.Profile.select(gfxstream, virgl, linuxFirstGpu, linuxFirstVirgl, encoded);
        }
        if (mode == Mode.SOFTWARE_X11) return UbuntuLiveMedia.Profile.SOFTWARE_X11;
        if (mode == Mode.MAVK && !linuxFirstVirgl) {
            throw new IllegalStateException("Explicit MAVK requires Linux-first Live media");
        }
        if (linuxFirstVirgl) {
            return encoded && mode == Mode.VIRGL ? UbuntuLiveMedia.Profile.ENCODED
                    : UbuntuLiveMedia.Profile.VIRGL_LINUX_FIRST;
        }
        // Explicit modes must not inherit incompatible legacy experiment flags.
        return UbuntuLiveMedia.Profile.VIRGL;
    }

    public static Mode requested(SharedPreferences prefs) {
        if (prefs.contains(PREFERENCE)) {
            String value = prefs.getString(PREFERENCE, Mode.BASELINE.name());
            try {
                Mode mode = Mode.valueOf(value);
                return mode == Mode.MAVK && !MavkRuntimeAssets.ENABLED ? Mode.BASELINE : mode;
            }
            catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Unknown explicit graphics profile: " + value, error);
            }
        }
        // Old toggle omitted only GpuConfig; it never selected a CPU guest renderer.
        return Mode.BASELINE;
    }

    static Effective resolve(SharedPreferences prefs, Intent intent, boolean hostVirgl, boolean mavk) {
        return resolve(prefs, intent, hostVirgl, mavk, requested(prefs));
    }

    static Effective resolve(SharedPreferences prefs, Intent intent, boolean hostVirgl, boolean mavk, Mode mode) {
        boolean explicit = mode != Mode.BASELINE;
        boolean experimental = experimental(prefs)
                || intent != null && (intent.getBooleanExtra("gfxstream_aligned_ring_probe", false)
                || intent.getBooleanExtra("venus_gpu_probe", false));
        String conflict = explicit && experimental ? "ignored-legacy-experimental-overrides" : "none";
        if (explicit && mode != Mode.MAVK && mavk) conflict += ";ignored-mavk-transport-selection";
        return switch (mode) {
            case HEADLESS -> new Effective(mode, "none", "none", "none", false, false, conflict);
            case PLATFORM_2D -> new Effective(mode, "platform-default", "unchanged", "raw-rfb", true, false, conflict);
            case SOFTWARE_X11 -> new Effective(mode, "platform-default", "cpu-x11", "raw-rfb", true, false, conflict);
            case VIRGL -> new Effective(mode, "virglrenderer", "virgl", "auto", true, true, conflict);
            case MAVK -> {
                if (!mavk) throw new IllegalStateException("Explicit MAVK requires the existing Mavk media/transport selection");
                // Mavk renders on Android through vsock; AVF only supplies the guest display.
                yield new Effective(mode, "platform-default", "mavk-preserved", "mavk", true, false, conflict);
            }
            case BASELINE -> {
                boolean aligned = intent != null && intent.getBooleanExtra("gfxstream_aligned_ring_probe", false);
                boolean venus = intent != null && intent.getBooleanExtra("venus_gpu_probe", false);
                boolean omit = legacy2d(prefs, hostVirgl, mavk) && !aligned && !venus;
                String backend = "platform-default";
                if (!omit) {
                    if (hostVirgl) backend = aligned ? "gfxstream" : "virglrenderer";
                    else if (prefs.getBoolean("linux_gpu_gfxstream_vk_hostmem_experimental", false)
                            || prefs.getBoolean("linux_gpu_gfxstream_vulkan_experimental", false)) backend = "gfxstream";
                    else if (prefs.getBoolean("linux_gpu_virgl_experimental", false)) backend = "virglrenderer";
                }
                yield new Effective(mode, backend, "unchanged", mavk ? "mavk" : "auto",
                        true, !"platform-default".equals(backend), "none");
            }
        };
    }

    static boolean legacy2d(SharedPreferences prefs, boolean hostVirgl, boolean mavk) {
        return hostVirgl && !mavk && !experimental(prefs)
                && prefs.getBoolean(UbuntuVmConfig.SOFTWARE_2D, false);
    }

    static boolean experimental(SharedPreferences prefs) {
        return prefs.getBoolean("linux_gpu_gfxstream_vk_hostmem_experimental", false)
                || prefs.getBoolean("linux_gpu_gfxstream_system_blob_experimental", false)
                || prefs.getBoolean("linux_gpu_gfxstream_vulkan_experimental", false)
                || prefs.getBoolean("linux_gpu_virgl_experimental", false);
    }
}
