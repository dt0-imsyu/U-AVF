// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import java.io.File;

/** Shared construction of custom AVF guests. Guest-specific devices are configured by callers. */
final class AvfConfigAdapter {
    private static final String AVF = "android.system.virtualmachine.";

    private AvfConfigAdapter() {}

    static Class<?> imageType() throws ReflectiveOperationException {
        return AvfCapabilities.type(AVF + "VirtualMachineCustomImageConfig");
    }

    static Object imageBuilder(Class<?> image, String name, String osName, File kernel)
            throws ReflectiveOperationException {
        Object builder = AvfCapabilities.type(image.getName() + "$Builder").getConstructor().newInstance();
        AvfCapabilities.required(builder, "setName", String.class, name);
        AvfCapabilities.optional(builder, "setOsName", String.class, osName);
        AvfCapabilities.required(builder, "setKernelPath", String.class, kernel.getAbsolutePath());
        return builder;
    }

    static void addDisk(Object builder, Class<?> diskType, File path, boolean readOnly)
            throws ReflectiveOperationException {
        var factory = AvfCapabilities.requiredMethod(diskType, readOnly ? "RODisk" : "RWDisk", String.class);
        Object disk = AvfCapabilities.invoke(factory, null, path.getAbsolutePath());
        AvfCapabilities.required(builder, "addDisk", diskType, disk);
    }

    static boolean configureNetwork(Object builder, boolean requested) throws ReflectiveOperationException {
        // A missing optional setter leaves the bus default (no network device).
        boolean available = AvfCapabilities.optional(builder, "useNetwork", boolean.class, requested);
        return requested && available;
    }

    static Object vmBuilder(Context context, long memoryBytes, String topology)
            throws ReflectiveOperationException {
        return vmBuilder(context, memoryBytes, topology, true);
    }

    static Object vmBuilder(Context context, long memoryBytes, String topology, boolean useHugepages)
            throws ReflectiveOperationException {
        Class<?> config = AvfCapabilities.type(AVF + "VirtualMachineConfig");
        Object builder = AvfCapabilities.type(config.getName() + "$Builder").getConstructor(Context.class)
                .newInstance(context);
        AvfCapabilities.required(builder, "setProtectedVm", boolean.class, false);
        AvfCapabilities.required(builder, "setMemoryBytes", long.class, memoryBytes);
        configureTopology(builder, config, topology);
        boolean uclamp = AvfCapabilities.optional(builder, "setShouldBoostUclamp", boolean.class, true);
        boolean hugepages = useHugepages
                && AvfCapabilities.optional(builder, "setShouldUseHugepages", boolean.class, true);
        android.util.Log.i("UAVF-AVF", "AVF vmBuilder mem=" + (memoryBytes >> 20)
                + "MiB topo=" + topology + " boostUclamp=" + uclamp + " hugepages=" + hugepages);
        return builder;
    }

    static boolean configureTopology(Object builder, Class<?> config, String topology)
            throws ReflectiveOperationException {
        var value = topologyValue(config, topology);
        return value != null && AvfCapabilities.optional(builder, "setCpuTopology", int.class, value);
    }

    static boolean configureUart(Object builder) throws ReflectiveOperationException {
        return AvfCapabilities.optional(builder, "setConsoleInputDevice", String.class, "ttyS0");
    }

    static boolean configureRawInput(Object raw) {
        try {
            return AvfCapabilities.clearRawInputDevices(raw);
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            android.util.Log.i("UAVF-AVF", "Keeping the framework default for inputDevices", unavailable);
            return false;
        }
    }

    private static Integer topologyValue(Class<?> config, String topology) {
        try {
            var field = config.getField(topology);
            if (field.getType() == int.class && java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                return field.getInt(null);
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return null;
        }
        return null;
    }

    static String ubuntuTopology(Context context, long memoryBytes, String requested)
            throws ReflectiveOperationException {
        if (!AvfLaunchProfile.MATCH_HOST.equals(requested)) return requested;
        Class<?> config = AvfCapabilities.type(AVF + "VirtualMachineConfig");
        try {
            if (topologyValue(config, requested) == null) return AvfLaunchProfile.ONE_CPU;
            var builder = AvfCapabilities.type(config.getName() + "$Builder");
            AvfCapabilities.method(builder, "setCpuTopology", int.class);
            return requested;
        } catch (NoSuchMethodException | AvfCapabilities.Failure missing) {
            var tested = AvfLaunchProfile.current(context);
            if (tested != null && tested.memoryBytes() == memoryBytes) return tested.topology();
            return AvfLaunchProfile.ONE_CPU;
        }
    }
}
