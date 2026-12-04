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
        Class<?> config = AvfCapabilities.type(AVF + "VirtualMachineConfig");
        Object builder = AvfCapabilities.type(config.getName() + "$Builder").getConstructor(Context.class)
                .newInstance(context);
        AvfCapabilities.required(builder, "setProtectedVm", boolean.class, false);
        AvfCapabilities.required(builder, "setMemoryBytes", long.class, memoryBytes);
        if (AvfLaunchProfile.ONE_CPU.equals(topology)) {
            // The framework default is one CPU. The disposable guest verifies the
            // actual count on builds that do not publish the explicit API.
            int value;
            try {
                value = topologyValue(config, topology);
            } catch (NoSuchFieldException absent) {
                // No field to pass. Keep the platform default.
                return builder;
            }
            AvfCapabilities.optional(builder, "setCpuTopology", int.class, value);
        } else {
            AvfCapabilities.required(builder, "setCpuTopology", int.class, topologyValue(config, topology));
        }
        return builder;
    }

    private static int topologyValue(Class<?> config, String topology) throws ReflectiveOperationException {
        var field = config.getField(topology);
        if (field.getType() != int.class || !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
            throw new AvfCapabilities.Failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                    config.getName() + "." + topology + " must be a static int", null);
        }
        return field.getInt(null);
    }

    static String ubuntuTopology(Context context, long memoryBytes, String requested)
            throws ReflectiveOperationException {
        if (!AvfLaunchProfile.MATCH_HOST.equals(requested)) return requested;
        Class<?> config = AvfCapabilities.type(AVF + "VirtualMachineConfig");
        try {
            topologyValue(config, requested);
            var builder = AvfCapabilities.type(config.getName() + "$Builder");
            AvfCapabilities.method(builder, "setCpuTopology", int.class);
            return requested;
        } catch (NoSuchFieldException | NoSuchMethodException missing) {
            var tested = AvfLaunchProfile.current(context);
            if (tested != null && tested.memoryBytes() == memoryBytes) return tested.topology();
            throw missing;
        }
    }
}
