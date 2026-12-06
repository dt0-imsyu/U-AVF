package com.example.winavf;

import android.content.Intent;
import android.content.SharedPreferences;
import com.example.winavf.storage.UbuntuLiveMedia;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/** Checks that the opt-in 2D path is manual and leaves other GPU profiles alone. */
public final class UbuntuGpuPolicyTest {
    public static void main(String[] args) throws Exception {
        Map<String, Object> values = new HashMap<>();
        SharedPreferences prefs = preferences(values);
        check(!UbuntuVmConfig.software2d(prefs, true, false), "manual mode defaults off");

        values.put(UbuntuVmConfig.SOFTWARE_2D, true);
        check(UbuntuVmConfig.software2d(prefs, true, false), "manual mode enables on VirGL product path");
        check(!UbuntuVmConfig.software2d(prefs, false, false), "manual mode does not replace non-VirGL profiles");
        check(!UbuntuVmConfig.software2d(prefs, true, true), "Mavk path is preserved");

        var software = new UbuntuVmConfig.Options("ubuntu", 1L << 30, "CPU_TOPOLOGY_ONE_CPU",
                1280, 800, 60, false, true, true, false);
        check(UbuntuVmConfig.describeGpu(prefs, null, software).contains("SOFTWARE_2D_NO_GPU_CONFIG"),
                "2D mode omits explicit GPU configuration");

        values.put(UbuntuVmConfig.SOFTWARE_2D, false);
        var hardware = new UbuntuVmConfig.Options("ubuntu", 1L << 30, "CPU_TOPOLOGY_ONE_CPU",
                1280, 800, 60, false, true, false, false);
        check(UbuntuVmConfig.describeGpu(prefs, null, hardware).contains("backend=virglrenderer"),
                "existing VirGL path remains default when toggle is off");

        values.put("linux_gpu_virgl_experimental", true);
        values.put(UbuntuVmConfig.SOFTWARE_2D, true);
        check(!UbuntuVmConfig.software2d(prefs, true, false), "explicit GPU override takes precedence");
        check(UbuntuVmConfig.describeGpu(prefs, null, software).contains("backend=virglrenderer"),
                "explicit experimental VirGL remains enabled");

        values.clear();
        values.put(UbuntuVmConfig.SOFTWARE_2D, true);
        var mavk = new UbuntuVmConfig.Options("ubuntu", 1L << 30, "CPU_TOPOLOGY_ONE_CPU",
                1280, 800, 60, false, true, false, true);
        check(UbuntuVmConfig.describeGpu(prefs, null, mavk).contains("backend=virglrenderer"),
                "Mavk retains its previous host GPU profile");

        // Deliberately no nested GpuConfig: looking up even its Builder fails this spy.
        for (var mode : new GraphicsProfile.Mode[]{GraphicsProfile.Mode.HEADLESS,
                GraphicsProfile.Mode.PLATFORM_2D, GraphicsProfile.Mode.SOFTWARE_X11}) {
            values.put(GraphicsProfile.PREFERENCE, mode.name());
            for (String override : new String[]{"linux_gpu_virgl_experimental",
                    "linux_gpu_gfxstream_vulkan_experimental", "linux_gpu_gfxstream_vk_hostmem_experimental",
                    "linux_gpu_gfxstream_system_blob_experimental"}) {
                values.put(override, true);
                var effective = GraphicsProfile.resolve(prefs, null, true, false);
                check(!effective.gpu(), "explicit " + mode + " beats " + override);
                check(effective.conflicts().contains("ignored-legacy"), "conflict reported");
                DisplayOnlyImage image = new DisplayOnlyImage();
                UbuntuVmConfig.configureGraphics(DisplayOnlyImage.class, image, prefs, null, hardware);
                check(image.display == (mode != GraphicsProfile.Mode.HEADLESS), "display builder policy " + mode);
                values.remove(override);
            }
        }
        values.put(GraphicsProfile.PREFERENCE, "SOFTWARE_X11");
        for (String probe : new String[]{"gfxstream_aligned_ring_probe", "venus_gpu_probe"}) {
            Intent intent = new Intent().putExtra(probe, true);
            var effective = GraphicsProfile.resolve(prefs, intent, true, false);
            check(!effective.gpu(), "explicit CPU policy beats intent " + probe);
            check(effective.conflicts().contains("ignored-legacy"), "intent conflict reported");
            UbuntuVmConfig.configureGraphics(DisplayOnlyImage.class, new DisplayOnlyImage(), prefs, intent, hardware);
        }
        check("cpu-x11".equals(GraphicsProfile.resolve(prefs, null, false, false).guestRenderer()),
                "software CPU policy does not depend on host renderer name");
        check("raw-rfb".equals(GraphicsProfile.resolve(prefs, null, false, false).transport()),
                "software does not use GPU encoded capture");
        values.put(GraphicsProfile.PREFERENCE, "VIRGL");
        check(UbuntuVmConfig.describeGpu(prefs, null, hardware).contains("backend=virglrenderer"), "explicit VirGL");
        values.put(GraphicsProfile.PREFERENCE, "MAVK");
        check(GraphicsProfile.requested(prefs) == GraphicsProfile.Mode.MAVK,
                "1.3 release enables a saved Mavk profile");
        check("mavk".equals(GraphicsProfile.resolve(prefs, null, true, true, GraphicsProfile.Mode.MAVK)
                .transport()), "internal Mavk policy remains available for development");
        values.put("linux_gpu_virgl_experimental", true);
        var liveMavk = new UbuntuVmConfig.Options("ubuntu", 1L << 30, "CPU_TOPOLOGY_ONE_CPU",
                1920, 1200, 60, false, true, false, true, GraphicsProfile.Mode.MAVK);
        var mavkPolicy = GraphicsProfile.resolve(prefs, null, true, true, GraphicsProfile.Mode.MAVK);
        check(!mavkPolicy.gpu() && mavkPolicy.display(), "Mavk uses the AVF display without requesting VirGL");
        check(UbuntuVmConfig.describeGpu(prefs, null, liveMavk).contains("MAVK_PRESERVED_PLATFORM_DEFAULT"),
                "legacy VirGL flags cannot add an explicit GPU to Mavk Live");
        var mavkImage = new DisplayOnlyImage();
        UbuntuVmConfig.configureGraphics(DisplayOnlyImage.class, mavkImage, prefs, null, liveMavk);
        check(mavkImage.display, "the Mavk guest retains its normal AVF display");
        values.remove("linux_gpu_virgl_experimental");
        boolean rejected = false;
        try { GraphicsProfile.resolve(prefs, null, true, false, GraphicsProfile.Mode.MAVK); }
        catch (IllegalStateException expected) { rejected = true; }
        check(rejected, "Mavk without matching media must fail visibly");
        values.put(GraphicsProfile.PREFERENCE, "unknown");
        rejected = false;
        try { GraphicsProfile.requested(prefs); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "invalid saved policy cannot silently change defaults");
        for (var mode : GraphicsProfile.Mode.values()) {
            var selected = GraphicsProfile.liveMedia(mode, false,
                    mode == GraphicsProfile.Mode.BASELINE, false, true, false);
            check(selected == (mode == GraphicsProfile.Mode.SOFTWARE_X11
                    ? UbuntuLiveMedia.Profile.SOFTWARE_X11 : UbuntuLiveMedia.Profile.VIRGL_LINUX_FIRST),
                    "standard Linux-first media for explicit " + mode + " without legacy VirGL toggle");
        }
        check(GraphicsProfile.liveMedia(GraphicsProfile.Mode.BASELINE, true, false, true, false, false)
                == UbuntuLiveMedia.Profile.GFXSTREAM_LINUX_FIRST, "legacy Gfxstream media unchanged");
        check(GraphicsProfile.liveMedia(GraphicsProfile.Mode.BASELINE, false, true, false, true, true)
                == UbuntuLiveMedia.Profile.ENCODED, "legacy encoded media unchanged");
        check(GraphicsProfile.liveMedia(GraphicsProfile.Mode.SOFTWARE_X11, true, true, true, true, true)
                == UbuntuLiveMedia.Profile.SOFTWARE_X11, "software media ignores conflicting legacy flags");
        check(!UbuntuLiveMedia.Profile.SOFTWARE_X11.markerName().equals(
                UbuntuLiveMedia.Profile.VIRGL_LINUX_FIRST.markerName()), "software has isolated Live cache marker");
        values.clear();
        var defaults = GraphicsProfile.resolve(prefs, null, false, false);
        check(!defaults.gpu() && "platform-default".equals(defaults.backend()), "default omitted GPU reported accurately");
        values.put("linux_gpu_gfxstream_system_blob_experimental", true);
        check(!GraphicsProfile.resolve(prefs, null, false, false).gpu(), "feature flag alone does not create GPU");
        values.clear();
        check("gfxstream".equals(GraphicsProfile.resolve(prefs,
                new Intent().putExtra("gfxstream_aligned_ring_probe", true), true, false).backend()),
                "baseline aligned probe reports actual backend");
        rejected = false;
        try { GraphicsProfile.requireInstalledSupport(GraphicsProfile.Mode.SOFTWARE_X11); }
        catch (IllegalStateException expected) { rejected = true; }
        check(rejected, "unprovisioned installed software runtime rejected in preflight");
        for (var mode : GraphicsProfile.Mode.values()) {
            if (mode != GraphicsProfile.Mode.SOFTWARE_X11) GraphicsProfile.requireInstalledSupport(mode);
        }
        System.out.println("UBUNTU_GPU_POLICY_TEST=PASS");
    }

    private static SharedPreferences preferences(Map<String, Object> values) {
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBoolean" -> values.getOrDefault(args[0], args[1]);
                    case "getString" -> values.getOrDefault(args[0], args[1]);
                    case "contains" -> values.containsKey(args[0]);
                    default -> throw new AssertionError(method.getName());
                });
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static final class DisplayOnlyImage {
        boolean display;
        public void setDisplayConfig(DisplayConfig value) { display = true; }
        public static final class DisplayConfig {
            public static final class Builder {
                public void setWidth(int value) {}
                public void setHeight(int value) {}
                public void setHorizontalDpi(int value) {}
                public void setVerticalDpi(int value) {}
                public void setRefreshRate(int value) {}
                public DisplayConfig build() { return new DisplayConfig(); }
            }
        }
    }
}
