// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import java.io.File;

/** Builds the Android AVF configuration for an Ubuntu boot. */
final class UbuntuVmConfig {
    private static final String FRAMEWORK = "android.system.virtualmachine.";
    static final String GENERIC_VM = "winavf-generic-ubuntu-24045";
    static final String SOFTWARE_2D = "linux_gpu_software_2d";
    private static final String[] GFXSTREAM_CONTEXTS = {"gfxstream-gles", "gfxstream-vulkan", "gfxstream-composer"};

    record Media(File kernel, File writableDisk, File iso, File extraDisk, boolean writableExtraDisk) {
        Media(File kernel, File writableDisk, File iso, File extraDisk) {
            this(kernel, writableDisk, iso, extraDisk, false);
        }
    }

    record Options(String name, long memoryBytes, String cpuTopology, int width, int height, int refreshHz,
                   boolean disableUdmabuf, boolean hostVirgl, boolean software2d, boolean mavk,
                   GraphicsProfile.Mode graphicsMode) {
        Options(String name, long memoryBytes, String cpuTopology, int width, int height, int refreshHz,
                boolean disableUdmabuf, boolean hostVirgl, boolean software2d, boolean mavk) {
            this(name, memoryBytes, cpuTopology, width, height, refreshHz, disableUdmabuf, hostVirgl, software2d, mavk, null);
        }

        GraphicsProfile.Effective graphics(SharedPreferences prefs, Intent intent) {
            var mode = graphicsMode == null ? GraphicsProfile.requested(prefs) : graphicsMode;
            return GraphicsProfile.resolve(prefs, intent, hostVirgl, mavk, mode);
        }
        Options(String name, long memoryBytes, String cpuTopology, int width, int height, int refreshHz,
                boolean disableUdmabuf, boolean hostVirgl) {
            this(name, memoryBytes, cpuTopology, width, height, refreshHz, disableUdmabuf, hostVirgl, false, false);
        }
    }

    private record Gpu(String backend, boolean vulkan, String[] contexts, String features) {}

    private UbuntuVmConfig() {}

    static Object build(Context context, SharedPreferences prefs, Intent intent, Media media, Options options)
            throws Exception {
        return build(context, prefs, intent, media, options, true);
    }

    static Object build(Context context, SharedPreferences prefs, Intent intent, Media media, Options options,
                        boolean useHugepages) throws Exception {
        Class<?> imageType = AvfConfigAdapter.imageType();
        Object image = AvfConfigAdapter.imageBuilder(imageType, options.name(), "ubuntu-24.04.5-stock", media.kernel());
        boolean networkRequested = prefs.getBoolean("linux_internet_enabled", true);
        if (!AvfConfigAdapter.configureNetwork(image, networkRequested) && networkRequested) {
            Log.w("UAVF-AVF", "Ubuntu network unavailable: AVF builder has no useNetwork(boolean) method");
        }
        configureAudio(imageType, image, prefs);
        // Android 17 / MT6991 GenieZone virtio_balloon corrupts Ubuntu Live SquashFS (I/O error).
        boolean balloon = prefs.getBoolean("linux_auto_memory_balloon", false);
        AvfCapabilities.optional(image, "useAutoMemoryBalloon", boolean.class, balloon);
        Log.i("UAVF-AVF", "Ubuntu useAutoMemoryBalloon=" + balloon + " ramBytes=" + options.memoryBytes());
        configureDisks(imageType, image, media);
        configureGraphics(imageType, image, prefs, intent, options);
        return vmConfig(context, options, imageType, finish(image), useHugepages);
    }

    static void configureGraphics(Class<?> imageType, Object image, SharedPreferences prefs,
                                  Intent intent, Options options) throws Exception {
        var profile = options.graphics(prefs, intent);
        if (profile.display()) configureDisplay(imageType, image, options);
        Gpu selected = gpu(prefs, intent, options);
        Log.i("UAVF-GPU", "Ubuntu GPU profile=" + describeGpu(prefs, intent, options));
        configureGpu(imageType, image, selected);
    }

    static boolean software2d(SharedPreferences prefs, boolean hostVirgl, boolean mavk) {
        return GraphicsProfile.legacy2d(prefs, hostVirgl, mavk);
    }

    private static boolean explicitGpuOverride(SharedPreferences prefs) {
        return prefs.getBoolean("linux_gpu_gfxstream_vk_hostmem_experimental", false)
                || prefs.getBoolean("linux_gpu_gfxstream_system_blob_experimental", false)
                || prefs.getBoolean("linux_gpu_gfxstream_vulkan_experimental", false)
                || prefs.getBoolean("linux_gpu_virgl_experimental", false);
    }

    private static void configureAudio(Class<?> imageType, Object image, SharedPreferences prefs) throws Exception {
        if (!prefs.getBoolean("linux_audio_output_enabled", true)
                || !prefs.getBoolean("linux_audio_avf_native_experimental", false)) return;
        Object audio = builder(imageType, "$AudioConfig");
        set(audio, "setUseSpeaker", boolean.class, true);
        set(audio, "setUseMicrophone", boolean.class, false);
        attach(image, "setAudioConfig", finish(audio));
    }

    private static void configureDisks(Class<?> imageType, Object image, Media media) throws Exception {
        Class<?> diskType = Class.forName(imageType.getName() + "$Disk");
        AvfConfigAdapter.addDisk(image, diskType, media.writableDisk(), false);
        if (media.iso() != null) AvfConfigAdapter.addDisk(image, diskType, media.iso(), true);
        if (media.extraDisk() != null) {
            AvfConfigAdapter.addDisk(image, diskType, media.extraDisk(), !media.writableExtraDisk());
        }
    }

    private static void configureDisplay(Class<?> imageType, Object image, Options options) throws Exception {
        Object display = builder(imageType, "$DisplayConfig");
        set(display, "setWidth", int.class, options.width());
        set(display, "setHeight", int.class, options.height());
        set(display, "setHorizontalDpi", int.class, 160);
        set(display, "setVerticalDpi", int.class, 160);
        set(display, "setRefreshRate", int.class, options.refreshHz());
        Log.i("UAVF-Display", "Guest virtual display refresh request=" + options.refreshHz());
        attach(image, "setDisplayConfig", finish(display));
    }

    private static Gpu gpu(SharedPreferences prefs, Intent intent, Options options) {
        var profile = options.graphics(prefs, intent);
        if (!profile.gpu()) return null;
        if (profile.mode() == GraphicsProfile.Mode.VIRGL) {
            return new Gpu("virglrenderer", false, new String[]{"virgl2"}, null);
        }
        boolean alignedRingProbe = intent != null && intent.getBooleanExtra("gfxstream_aligned_ring_probe", false);
        boolean venusProbe = intent != null && intent.getBooleanExtra("venus_gpu_probe", false);
        if (options.software2d() && !explicitGpuOverride(prefs) && !alignedRingProbe && !venusProbe) return null;
        if (options.hostVirgl()) {
            // These transient modes are diagnostic overrides of the usual VirGL2 host renderer.
            if (alignedRingProbe) {
                return new Gpu("gfxstream", true, GFXSTREAM_CONTEXTS, "ExternalBlob:disabled");
            }
            return new Gpu("virglrenderer", venusProbe, venusProbe ? new String[]{"virgl2", "venus"}
                    : new String[]{"virgl2"}, null);
        }
        if (prefs.getBoolean("linux_gpu_gfxstream_vk_hostmem_experimental", false)) {
            String features = prefs.getBoolean("linux_gpu_gfxstream_system_blob_experimental", false)
                    ? "SystemBlob:enabled"
                    : options.disableUdmabuf() ? "VulkanAllocateHostVisibleAsUdmabuf:disabled"
                    : "VulkanAllocateHostMemory:enabled";
            return new Gpu("gfxstream", true, GFXSTREAM_CONTEXTS, features);
        }
        if (prefs.getBoolean("linux_gpu_gfxstream_vulkan_experimental", false)) {
            return new Gpu("gfxstream", false, new String[]{"gfxstream-gles"}, null);
        }
        if (prefs.getBoolean("linux_gpu_virgl_experimental", false)) {
            return new Gpu("virglrenderer", false, new String[]{"virgl2"}, null);
        }
        return null;
    }

    static String describeGpu(SharedPreferences prefs, Intent intent, Options options) {
        return options.graphics(prefs, intent).descriptor()
                + "," + describe(gpu(prefs, intent, options), options);
    }

    private static String describe(Gpu gpu, Options options) {
        if (gpu == null) {
            if (options.mavk()) return "MAVK_PRESERVED_PLATFORM_DEFAULT";
            return options.software2d() ? "SOFTWARE_2D_NO_GPU_CONFIG" : "PLATFORM_DEFAULT_NO_GPU_CONFIG";
        }
        return "backend=" + gpu.backend() + ",vulkan=" + gpu.vulkan()
                + ",contexts=" + String.join(",", gpu.contexts())
                + (gpu.features() == null ? "" : ",features=" + gpu.features());
    }

    private static void configureGpu(Class<?> imageType, Object image, Gpu gpu) throws Exception {
        // Omit GpuConfig entirely for the platform-default policy. This does not
        // establish a particular host renderer or prove guest desktop support.
        if (gpu == null) return;
        Object config = builder(imageType, "$GpuConfig");
        set(config, "setBackend", String.class, gpu.backend());
        set(config, "setRendererUseEgl", Boolean.class, true);
        set(config, "setRendererUseGles", Boolean.class, true);
        set(config, "setRendererUseGlx", Boolean.class, false);
        set(config, "setRendererUseSurfaceless", Boolean.class, true);
        set(config, "setRendererUseVulkan", Boolean.class, gpu.vulkan());
        set(config, "setContextTypes", String[].class, gpu.contexts());
        if (gpu.features() != null) set(config, "setRendererFeatures", String.class, gpu.features());
        attach(image, "setGpuConfig", finish(config));
    }

    private static Object vmConfig(Context context, Options options, Class<?> imageType, Object image,
                                   boolean useHugepages) throws Exception {
        Object vm = AvfConfigAdapter.vmBuilder(context, options.memoryBytes(), options.cpuTopology(), useHugepages);
        AvfCapabilities.optional(vm, "setDebugLevel", int.class, 1);
        AvfConfigAdapter.configureUart(vm);
        AvfCapabilities.optional(vm, "setVmOutputCaptured", boolean.class, true);
        AvfCapabilities.optional(vm, "setVmConsoleInputSupported", boolean.class, true);
        set(vm, "setCustomImageConfig", imageType, image);
        return finish(vm);
    }

    private static Object builder(Class<?> owner, String type) throws Exception {
        return Class.forName(owner.getName() + type + "$Builder").getConstructor().newInstance();
    }

    private static void attach(Object target, String method, Object value) throws Exception {
        set(target, method, value.getClass(), value);
    }

    private static void set(Object target, String method, Class<?> type, Object value) throws Exception {
        target.getClass().getMethod(method, type).invoke(target, value);
    }

    private static Object finish(Object target) throws Exception {
        return target.getClass().getMethod("build").invoke(target);
    }
}
