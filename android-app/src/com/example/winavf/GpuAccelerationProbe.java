// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.diagnostics.GpuProbeReport;

/**
 * Host JNI entrypoint for the 4-stage Vulkan + AHardwareBuffer GPU acceleration probe
 * (libuavf_gpu_probe.so). Cached per process so repeated diagnostic reads never thrash
 * the host Vulkan loader.
 */
final class GpuAccelerationProbe {
    private static volatile String cachedRaw;

    private static native String nativeRunProbe();

    private GpuAccelerationProbe() {}

    static String runRaw() {
        String existing = cachedRaw;
        if (existing != null) return existing;
        synchronized (GpuAccelerationProbe.class) {
            if (cachedRaw != null) return cachedRaw;
            try {
                System.loadLibrary("uavf_gpu_probe");
                String result = nativeRunProbe();
                if (result != null && !result.isBlank()) {
                    cachedRaw = result;
                    return result;
                }
            } catch (Throwable error) {
                android.util.Log.w("UAVF-GpuProbe", "Native 4-stage probe unavailable, trying legacy bridge", error);
            }
            // Fallback to legacy libmavk_runtime_probe.so if bundled
            String legacy = MavkDisplayService.probeHostMavkReadiness();
            cachedRaw = legacy != null ? legacy : "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|vendor=unknown|gpu=unknown|detail=probe_unavailable";
            return cachedRaw;
        }
    }

    static GpuProbeReport run() {
        return GpuProbeReport.parse(runRaw());
    }
}
