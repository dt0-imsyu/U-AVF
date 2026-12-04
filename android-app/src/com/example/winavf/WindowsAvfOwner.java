// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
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
    private final Object serviceHolder;
    private final Object service;
    private final Object parcel;
    private final Method create;
    private final Method start;
    private final Method stop;
    private final Method connectVsock;
    private final Method getState;
    private final int deadState;
    private Binder lifecycleCallback;

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly) throws ReflectiveOperationException {
        return rawConfig(context, wrapper, disk, memoryBytes, matchHostCpus, readOnly, null);
    }

    static Object rawConfig(Context context, File wrapper, File disk, long memoryBytes,
                            boolean matchHostCpus, boolean readOnly, File recovery) throws ReflectiveOperationException {
        Class<?> custom = AvfConfigAdapter.imageType();
        Object customBuilder = AvfConfigAdapter.imageBuilder(custom, "VmRun", "", wrapper);
        AvfConfigAdapter.configureNetwork(customBuilder, false);
        AvfCapabilities.optional(customBuilder, "useAutoMemoryBalloon", boolean.class, true);
        Class<?> diskType = AvfCapabilities.type(custom.getName() + "$Disk");
        if (recovery != null) AvfConfigAdapter.addDisk(customBuilder, diskType, recovery, true);
        AvfConfigAdapter.addDisk(customBuilder, diskType, disk, readOnly);
        Object image = AvfCapabilities.required(customBuilder, "build");

        Class<?> config = AvfCapabilities.type("android.system.virtualmachine.VirtualMachineConfig");
        Object builder = AvfConfigAdapter.vmBuilder(context, memoryBytes,
                matchHostCpus ? "CPU_TOPOLOGY_MATCH_HOST" : "CPU_TOPOLOGY_ONE_CPU");
        set(builder, "setConsoleInputDevice", String.class, "ttyS0");
        set(builder, "setCustomImageConfig", custom, image);
        Method toRaw = AvfCapabilities.declaredMethod(config, "toVsRawConfig");
        Object raw = AvfCapabilities.invoke(toRaw, AvfCapabilities.required(builder, "build"));
        if (!AvfCapabilities.clearRawInputDevices(raw))
            android.util.Log.i("UAVF-Windows", "AVF inputDevices is unavailable. Keeping framework defaults.");
        return raw;
    }

    WindowsAvfOwner(Object raw) throws ReflectiveOperationException {
        Class<?> parcelType = AvfCapabilities.type("android.system.virtualizationservice.VirtualMachineConfig");
        parcel = AvfCapabilities.invoke(AvfCapabilities.requiredMethod(parcelType, "rawConfig", raw.getClass()), null, raw);
        Class<?> owner = AvfCapabilities.type("android.system.virtualmachine.VirtualizationService");
        Method instance = AvfCapabilities.declaredMethod(owner, "getInstance");
        serviceHolder = AvfCapabilities.invoke(instance, null);
        Method binder = AvfCapabilities.declaredMethod(owner, "getBinder");
        service = AvfCapabilities.invoke(binder, serviceHolder);

        Class<?> serviceApi = AvfCapabilities.type("android.system.virtualizationservice.IVirtualizationService");
        Class<?> vmApi = AvfCapabilities.type("android.system.virtualizationservice.IVirtualMachine");
        connectVsock = AvfCapabilities.requiredMethod(vmApi, "connectVsock", int.class);
        stop = AvfCapabilities.requiredMethod(vmApi, "stop");
        getState = AvfCapabilities.requiredMethod(vmApi, "getState");
        deadState = AvfCapabilities.field(AvfCapabilities.type("android.system.virtualizationservice.VirtualMachineState"),
                "DEAD", false).getInt(null);
        create = AvfCapabilities.requiredMethod(serviceApi, "createVm", parcelType, ParcelFileDescriptor.class,
                ParcelFileDescriptor.class, ParcelFileDescriptor.class, ParcelFileDescriptor.class);
        start = AvfCapabilities.requiredMethod(vmApi, "start");
    }

    Object create(ParcelFileDescriptor serialOut, ParcelFileDescriptor serialIn,
                  ParcelFileDescriptor log) throws ReflectiveOperationException {
        return AvfCapabilities.invoke(create, service, parcel, serialOut, serialIn, log, null);
    }

    void start(Object vm) throws ReflectiveOperationException { AvfCapabilities.invoke(start, vm); }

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

    void stop(Object vm) throws ReflectiveOperationException { AvfCapabilities.invoke(stop, vm); }

    boolean hasExited(Object vm) throws ReflectiveOperationException {
        return ((Number) AvfCapabilities.invoke(getState, vm)).intValue() == deadState;
    }

    ParcelFileDescriptor connectVsock(Object vm, int port) throws ReflectiveOperationException {
        return (ParcelFileDescriptor) AvfCapabilities.invoke(connectVsock, vm, port);
    }

    private static void set(Object target, String name, Class<?> type, Object value)
            throws ReflectiveOperationException {
        AvfCapabilities.required(target, name, type, value);
    }
}
