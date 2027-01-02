// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.ParcelFileDescriptor;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.File;
import java.lang.reflect.Method;
import java.util.function.IntConsumer;

/** Shared AVF launch path for the verified Windows serial-console configuration. */
final class WindowsAvfOwner {
    // Retain the platform owner for the lifetime of its Binder and VM.
    private Object serviceHolder;
    private Object service;
    private Object rawConfig;
    private Object parcel;
    private final Method create;
    private Binder lifecycleCallback;

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly) throws ReflectiveOperationException {
        return rawConfig(context, wrapper, disk, memoryBytes, matchHostCpus, readOnly, null);
    }

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly, File recovery) throws ReflectiveOperationException {
        return rawConfig(context, wrapper, disk, memoryBytes, matchHostCpus, readOnly, recovery, true);
    }

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly, File recovery,
                            boolean useHugepages) throws ReflectiveOperationException {
        return rawConfig(context, wrapper, disk, memoryBytes, matchHostCpus, readOnly, recovery, useHugepages, null);
    }

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly, File recovery,
                            boolean useHugepages, File driverSyncDisk) throws ReflectiveOperationException {
        return rawConfig(context, wrapper, disk, memoryBytes, matchHostCpus, readOnly, recovery, useHugepages, driverSyncDisk, false);
    }

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly, File recovery,
                            boolean useHugepages, File driverSyncDisk, boolean networkEnabled) throws ReflectiveOperationException {
        Class<?> custom = AvfConfigAdapter.imageType();
        Object customBuilder = AvfConfigAdapter.imageBuilder(custom, "VmRun", "", wrapper);
        AvfConfigAdapter.configureNetwork(customBuilder, networkEnabled);
        // Disable auto memory ballooning (same reason as UbuntuVmConfig: Android 17 / MT6991
        // GenieZone ballooning can corrupt guest virtio-blk I/O).
        AvfCapabilities.optional(customBuilder, "useAutoMemoryBalloon", boolean.class, false);
        Class<?> diskType = AvfCapabilities.type(custom.getName() + "$Disk");
        // Only the disposable QA recovery image accepts writes for a WinPE startup report.
        if (recovery != null) AvfConfigAdapter.addDisk(customBuilder, diskType, recovery, !isDebuggableQa(context));
        AvfConfigAdapter.addDisk(customBuilder, diskType, disk, readOnly);
        if (driverSyncDisk != null && driverSyncDisk.isFile() && driverSyncDisk.length() > 0) {
            AvfConfigAdapter.addDisk(customBuilder, diskType, driverSyncDisk, true);
        }
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            File gpuStaging = new File(context.getFilesDir(), "uavf-gpu-staging.img");
            if (gpuStaging.isFile() && gpuStaging.length() > 0) {
                AvfConfigAdapter.addDisk(customBuilder, diskType, gpuStaging, true);
            }
        }
        Object image = AvfCapabilities.required(customBuilder, "build");

        Class<?> config = AvfCapabilities.type("android.system.virtualmachine.VirtualMachineConfig");
        Object builder = AvfConfigAdapter.vmBuilder(context, memoryBytes,
                matchHostCpus ? "CPU_TOPOLOGY_MATCH_HOST" : "CPU_TOPOLOGY_ONE_CPU", useHugepages);
        AvfConfigAdapter.configureUart(builder);
        set(builder, "setCustomImageConfig", custom, image);
        Method toRaw = AvfCapabilities.declaredMethod(config, "toVsRawConfig");
        Object raw = AvfCapabilities.invoke(toRaw, AvfCapabilities.required(builder, "build"));
        if (!AvfConfigAdapter.configureRawInput(raw))
            android.util.Log.i("UAVF-Windows", "AVF inputDevices is unavailable. Keeping framework defaults.");
        return raw;
    }

    static boolean isDebuggableQa(Context context) {
        return "com.example.winavf.releaseqa".equals(context.getPackageName())
                && (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    WindowsAvfOwner(Object raw) throws ReflectiveOperationException {
        rawConfig = raw;
        try {
            Class<?> parcelType = AvfCapabilities.type("android.system.virtualizationservice.VirtualMachineConfig");
            parcel = AvfCapabilities.invoke(AvfCapabilities.requiredMethod(parcelType, "rawConfig", raw.getClass()), null, raw);
            Class<?> owner = AvfCapabilities.type("android.system.virtualmachine.VirtualizationService");
            Method instance = AvfCapabilities.declaredMethod(owner, "getInstance");
            serviceHolder = AvfCapabilities.invoke(instance, null);
            Method binder = AvfCapabilities.declaredMethod(owner, "getBinder");
            service = AvfCapabilities.invoke(binder, serviceHolder);

            Class<?> serviceApi = AvfCapabilities.type("android.system.virtualizationservice.IVirtualizationService");
            create = AvfCapabilities.requiredMethod(serviceApi, "createVm", parcelType, ParcelFileDescriptor.class,
                    ParcelFileDescriptor.class, ParcelFileDescriptor.class, ParcelFileDescriptor.class);
        } catch (ReflectiveOperationException | RuntimeException | Error failure) {
            closeInputFds();
            throw failure;
        }
    }

    Object create(ParcelFileDescriptor serialOut, ParcelFileDescriptor serialIn,
                  ParcelFileDescriptor log) throws ReflectiveOperationException {
        try {
            return AvfCapabilities.invoke(create, service, parcel, serialOut, serialIn, log, null);
        } finally {
            // Binder already duplicated the rawConfig FDs into virtmgr; close our client-side copies
            // immediately so unlinking the disk image can never be pinned open by this Java process.
            closeInputFds();
        }
    }

    /** Closes all client-side ParcelFileDescriptors created by {@code VirtualMachineConfig.toVsRawConfig()}. */
    void closeInputFds() {
        Object raw = rawConfig;
        rawConfig = null;
        parcel = null;
        if (raw == null) return;
        closePfdField(raw, "kernel");
        closePfdField(raw, "initrd");
        closePfdField(raw, "bootloader");
        try {
            var disksField = raw.getClass().getField("disks");
            Object disksObj = disksField.get(raw);
            if (disksObj instanceof Object[] disks) {
                for (Object disk : disks) {
                    if (disk != null) closePfdField(disk, "image");
                }
            } else if (disksObj instanceof Iterable<?> iterable) {
                for (Object disk : iterable) {
                    if (disk != null) closePfdField(disk, "image");
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private static void closePfdField(Object target, String fieldName) {
        try {
            var field = target.getClass().getField(fieldName);
            Object val = field.get(target);
            if (val instanceof ParcelFileDescriptor pfd) {
                try { pfd.close(); } catch (java.io.IOException ignored) {}
                field.set(target, null);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    /** Releases all native/Binder handles owned by this VM session after it stops. */
    void close() {
        closeInputFds();
        lifecycleCallback = null;
        service = null;
        Object holder = serviceHolder;
        serviceHolder = null;
        if (holder instanceof AutoCloseable closeable) {
            try { closeable.close(); } catch (Exception ignored) {}
        }
    }

    void start(Object vm) throws ReflectiveOperationException { callVm(vm, "start"); }

    void observeDeath(Object vm, IntConsumer callback) throws ReflectiveOperationException {
        Class<?> api = AvfCapabilities.type("android.system.virtualizationservice.IVirtualMachineCallback");
        Class<?> stub = AvfCapabilities.type(api.getName() + "$Stub");
        var field = AvfCapabilities.field(stub, "TRANSACTION_onDied", true);
        int onDied = field.getInt(null);
        String descriptor = api.getName();
        lifecycleCallback = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != onDied) return super.onTransact(code, data, reply, flags);
                data.enforceInterface(descriptor);
                data.readInt(); // CID of this callback's VM.
                int reason = data.readInt();
                data.enforceNoDataAvail();
                callback.accept(reason);
                return true;
            }
        };
        lifecycleCallback.attachInterface(null, descriptor);
        Object proxy = AvfCapabilities.invoke(AvfCapabilities.requiredMethod(stub, "asInterface", IBinder.class),
                null, lifecycleCallback);
        AvfCapabilities.invoke(AvfCapabilities.requiredMethod(
                AvfCapabilities.type("android.system.virtualizationservice.IVirtualMachine"),
                "registerCallback", api), vm, proxy);
    }

    void stop(Object vm) throws ReflectiveOperationException { callVm(vm, "stop"); }

    boolean hasExited(Object vm) throws ReflectiveOperationException {
        int deadState = AvfCapabilities.field(AvfCapabilities.type("android.system.virtualizationservice.VirtualMachineState"),
                "DEAD", false).getInt(null);
        return ((Number) callVm(vm, "getState")).intValue() == deadState;
    }

    private static Object callVm(Object vm, String method) throws ReflectiveOperationException {
        var api = AvfCapabilities.type("android.system.virtualizationservice.IVirtualMachine");
        return AvfCapabilities.invoke(AvfCapabilities.requiredMethod(api, method), vm);
    }

    ParcelFileDescriptor connectVsock(Object vm, int port) throws ReflectiveOperationException {
        var api = AvfCapabilities.type("android.system.virtualizationservice.IVirtualMachine");
        return (ParcelFileDescriptor) AvfCapabilities.invoke(
                AvfCapabilities.requiredMethod(api, "connectVsock", int.class), vm, port);
    }

    private static void set(Object target, String name, Class<?> type, Object value)
            throws ReflectiveOperationException {
        AvfCapabilities.required(target, name, type, value);
    }
}
