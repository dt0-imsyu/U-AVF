// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import java.io.File;

/** Shared construction of custom AVF guests. Guest-specific devices are configured by callers. */
final class AvfConfigAdapter {
    private static final String AVF = "android.system.virtualmachine.";

    private AvfConfigAdapter() {}

    static Object manager(Context context) throws AvfCapabilities.Failure {
        Class<?> type = AvfCapabilities.type(AVF + "VirtualMachineManager");
        try {
            Object manager = context.getSystemService(type);
            if (manager != null) return manager;
        } catch (SecurityException denied) {
            throw managerFailure(AvfCapabilities.Kind.DENIED, type, denied);
        } catch (RuntimeException error) {
            throw managerFailure(AvfCapabilities.Kind.INVOCATION, type, error);
        } catch (LinkageError unavailable) {
            throw managerFailure(AvfCapabilities.Kind.LINKAGE, type, unavailable);
        }
        throw managerFailure(AvfCapabilities.Kind.SERVICE_UNAVAILABLE, type, null);
    }

    private static AvfCapabilities.Failure managerFailure(AvfCapabilities.Kind kind, Class<?> type, Throwable cause) {
        return new AvfCapabilities.Failure(kind, type.getName() + " service lookup", cause,
                type.getName(), "getSystemService", "(java.lang.Class)", "");
    }

    static Object create(Object manager, String name, Object config) throws AvfCapabilities.Failure {
        var method = AvfCapabilities.requiredMethod(manager.getClass(), "create", String.class, config.getClass());
        return AvfCapabilities.invoke(method, manager, name, config);
    }

    static Class<?> imageType() throws ReflectiveOperationException {
        return AvfCapabilities.type(AVF + "VirtualMachineCustomImageConfig");
    }

    static Object imageBuilder(Class<?> image, String name, String osName, File kernel)
            throws ReflectiveOperationException {
        Object builder = AvfCapabilities.construct(AvfCapabilities.type(image.getName() + "$Builder"), new Class<?>[0]);
        AvfCapabilities.optional(builder, "setName", String.class, name);
        AvfCapabilities.optional(builder, "setOsName", String.class, osName);
        AvfCapabilities.required(builder, "setKernelPath", String.class, kernel.getAbsolutePath());
        return builder;
    }

    static void addDisk(Object builder, Class<?> diskType, File path, boolean readOnly)
            throws ReflectiveOperationException {
        Object disk = readOnly ? readOnlyDisk(diskType, path) : disk(diskType, "RWDisk", path);
        AvfCapabilities.required(builder, "addDisk", diskType, disk);
    }

    static Object readOnlyDisk(Class<?> diskType, File path) throws AvfCapabilities.Failure {
        return disk(diskType, "RODisk", path);
    }

    private static Object disk(Class<?> diskType, String factory, File path) throws AvfCapabilities.Failure {
        return AvfCapabilities.invoke(AvfCapabilities.requiredMethod(diskType, factory, String.class),
                null, path.getAbsolutePath());
    }

    static boolean configureNetwork(Object builder, boolean requested) throws ReflectiveOperationException {
        // A missing optional setter leaves the bus default (no network device).
        boolean available = AvfCapabilities.optional(builder, "useNetwork", boolean.class, requested);
        return requested && available;
    }

    static Object vmBuilder(Context context, long memoryBytes, String topology)
            throws ReflectiveOperationException {
        Class<?> config = AvfCapabilities.type(AVF + "VirtualMachineConfig");
        Object builder = AvfCapabilities.construct(AvfCapabilities.type(config.getName() + "$Builder"),
                new Class<?>[]{Context.class}, context);
        AvfCapabilities.required(builder, "setProtectedVm", boolean.class, false);
        AvfCapabilities.required(builder, "setMemoryBytes", long.class, memoryBytes);
        configureTopology(builder, config, topology);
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

    static void configureConsoleCapture(Object builder, boolean input) throws ReflectiveOperationException {
        // AVF rejects capture and console input at build() unless DEBUG_LEVEL_FULL is set.
        if (!AvfCapabilities.optional(builder, "setDebugLevel", int.class, 1)) return;
        AvfCapabilities.optional(builder, "setVmOutputCaptured", boolean.class, true);
        if (input) AvfCapabilities.optional(builder, "setVmConsoleInputSupported", boolean.class, true);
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
