// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Exact API discovery, not a claim that a device can boot or render a guest. */
final class AvfCapabilities {
    private static final String AVF = "android.system.virtualmachine.";
    private static final String BINDER = "android.system.virtualizationservice.";

    enum Kind { MISSING_CLASS, MISSING_METHOD, SIGNATURE_MISMATCH, DENIED, INVOCATION, LINKAGE }

    static final class Failure extends ReflectiveOperationException {
        final Kind kind;

        Failure(Kind kind, String operation, Throwable cause) {
            super(kind + ": " + operation + (cause == null ? "" : ": " + cause), cause);
            this.kind = kind;
        }
    }

    private AvfCapabilities() {}

    static Class<?> type(String name) throws Failure {
        return type(name, AvfCapabilities.class.getClassLoader());
    }

    static Class<?> type(String name, ClassLoader loader) throws Failure {
        try {
            // Discovery must not initialize framework classes or contact Binder services.
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException error) {
            throw new Failure(Kind.MISSING_CLASS, name, error);
        } catch (SecurityException error) {
            throw new Failure(Kind.DENIED, name, error);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, name, error);
        }
    }

    /** No boxing, widening, overload guessing or hidden-API fallback. */
    static Method method(Class<?> owner, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        try {
            try {
                return owner.getMethod(name, parameters);
            } catch (NoSuchMethodException absent) {
                for (Method candidate : owner.getMethods()) {
                    if (candidate.getName().equals(name)) {
                        throw new Failure(Kind.SIGNATURE_MISMATCH, owner.getName() + "." + name, absent);
                    }
                }
                throw absent;
            }
        } catch (SecurityException error) {
            throw new Failure(Kind.DENIED, owner.getName() + "." + name, error);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, owner.getName() + "." + name, error);
        }
    }

    static Method declaredMethod(Class<?> owner, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        try {
            try {
                Method result = owner.getDeclaredMethod(name, parameters);
                result.setAccessible(true);
                return result;
            } catch (NoSuchMethodException absent) {
                for (Method candidate : owner.getDeclaredMethods()) {
                    if (candidate.getName().equals(name)) {
                        throw new Failure(Kind.SIGNATURE_MISMATCH, owner.getName() + "." + name, absent);
                    }
                }
                throw absent;
            }
        } catch (RuntimeException denied) {
            throw new Failure(Kind.DENIED, owner.getName() + "." + name, denied);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, owner.getName() + "." + name, error);
        }
    }

    static Constructor<?> constructor(Class<?> owner, Class<?>... parameters) throws Failure {
        try {
            return owner.getConstructor(parameters);
        } catch (NoSuchMethodException error) {
            throw new Failure(Kind.SIGNATURE_MISMATCH, owner.getName() + " constructor", error);
        } catch (SecurityException error) {
            throw new Failure(Kind.DENIED, owner.getName() + " constructor", error);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, owner.getName() + " constructor", error);
        }
    }

    static Field field(Class<?> owner, String name, boolean declared) throws Failure {
        try {
            Field result = declared ? owner.getDeclaredField(name) : owner.getField(name);
            if (declared) result.setAccessible(true);
            return result;
        } catch (NoSuchFieldException error) {
            throw new Failure(Kind.SIGNATURE_MISMATCH, owner.getName() + "." + name, error);
        } catch (RuntimeException error) {
            throw new Failure(Kind.DENIED, owner.getName() + "." + name, error);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, owner.getName() + "." + name, error);
        }
    }

    static boolean optional(Object target, String name, Class<?> parameterType, Object value)
            throws ReflectiveOperationException {
        Method resolved;
        try {
            resolved = method(target.getClass(), name, parameterType);
        } catch (NoSuchMethodException absent) {
            // Only resolution's exact absence is optional. Never swallow a target exception.
            if (absent.getClass() != NoSuchMethodException.class) throw absent;
            return false;
        }
        invoke(resolved, target, value);
        return true;
    }

    static Field optionalPublicArray(Class<?> owner, String name, String componentName) throws Failure {
        final Field resolved;
        try {
            resolved = owner.getField(name);
        } catch (NoSuchFieldException unavailable) {
            return null;
        } catch (SecurityException denied) {
            throw new Failure(Kind.DENIED, owner.getName() + "." + name, denied);
        } catch (LinkageError unavailable) {
            throw new Failure(Kind.LINKAGE, owner.getName() + "." + name, unavailable);
        }
        Class<?> component = resolved.getType().getComponentType();
        int modifiers = resolved.getModifiers();
        if (component == null || !componentName.equals(component.getName())
                || java.lang.reflect.Modifier.isStatic(modifiers) || java.lang.reflect.Modifier.isFinal(modifiers))
            throw new Failure(Kind.SIGNATURE_MISMATCH, owner.getName() + "." + name, null);
        return resolved;
    }

    static boolean clearRawInputDevices(Object raw) throws ReflectiveOperationException {
        Field input = optionalPublicArray(raw.getClass(), "inputDevices", BINDER + "InputDevice");
        if (input == null) return false;
        input.set(raw, java.lang.reflect.Array.newInstance(input.getType().getComponentType(), 0));
        return true;
    }

    static Object required(Object target, String name, Class<?> parameterType, Object value)
            throws ReflectiveOperationException {
        return invoke(requiredMethod(target.getClass(), name, parameterType), target, value);
    }

    static Object required(Object target, String name) throws ReflectiveOperationException {
        return invoke(requiredMethod(target.getClass(), name), target);
    }

    static Method requiredMethod(Class<?> owner, String name, Class<?>... parameters) throws Failure {
        try {
            return method(owner, name, parameters);
        } catch (Failure error) {
            throw error;
        } catch (NoSuchMethodException error) {
            throw new Failure(Kind.MISSING_METHOD, owner.getName() + "." + name, error);
        } catch (ReflectiveOperationException error) {
            throw new Failure(Kind.INVOCATION, owner.getName() + "." + name, error);
        }
    }

    static Object invoke(Method method, Object target, Object... values) throws Failure {
        if (!java.lang.reflect.Modifier.isStatic(method.getModifiers())
                && (target == null || !method.getDeclaringClass().isInstance(target))) {
            throw new Failure(Kind.SIGNATURE_MISMATCH, method + " receiver", null);
        }
        Class<?>[] parameters = method.getParameterTypes();
        if (parameters.length != values.length) {
            throw new Failure(Kind.SIGNATURE_MISMATCH, method.toString(), null);
        }
        for (int i = 0; i < parameters.length; i++) {
            Class<?> expected = boxed(parameters[i]);
            if ((values[i] == null && parameters[i].isPrimitive())
                    || (values[i] != null && !expected.isInstance(values[i]))) {
                throw new Failure(Kind.SIGNATURE_MISMATCH, method + " argument " + i, null);
            }
        }
        try {
            return method.invoke(target, values);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            throw new Failure(cause instanceof SecurityException ? Kind.DENIED : Kind.INVOCATION,
                    method.toString(), cause);
        } catch (IllegalAccessException | SecurityException error) {
            throw new Failure(Kind.DENIED, method.toString(), error);
        } catch (IllegalArgumentException error) {
            throw new Failure(Kind.SIGNATURE_MISMATCH, method.toString(), error);
        } catch (LinkageError error) {
            throw new Failure(Kind.LINKAGE, method.toString(), error);
        }
    }

    private static Class<?> boxed(Class<?> type) {
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return type;
    }

    static final class Snapshot {
        final String scope;
        final List<String> facts;
        final List<Failure> failures;

        Snapshot(String scope, List<String> facts, List<Failure> failures) {
            this.scope = scope;
            this.facts = Collections.unmodifiableList(new ArrayList<>(facts));
            this.failures = Collections.unmodifiableList(new ArrayList<>(failures));
        }

        boolean available() { return failures.isEmpty(); }

        void requireAvailable() throws Failure {
            if (!failures.isEmpty()) {
                Failure first = failures.get(0);
                Failure aggregate = new Failure(first.kind, scope + " preflight", first);
                for (int i = 1; i < failures.size(); i++) aggregate.addSuppressed(failures.get(i));
                throw aggregate;
            }
        }

        @Override public String toString() {
            StringBuilder report = new StringBuilder("scope=").append(scope)
                    .append("\nresult=API_DISCOVERY_ONLY_NOT_HARDWARE_PASS\n");
            for (String fact : facts) report.append(fact).append('\n');
            for (Failure failure : failures) report.append(failure.getMessage()).append('\n');
            return report.toString();
        }
    }

    private interface Check { void run() throws ReflectiveOperationException; }

    private static final class Discovery {
        final ClassLoader loader;
        final List<String> facts = new ArrayList<>();
        final List<Failure> failures = new ArrayList<>();

        Discovery(ClassLoader loader) { this.loader = loader; }

        void check(String label, Check check) {
            try {
                check.run();
                facts.add(label + "=AVAILABLE");
            } catch (Failure error) {
                failures.add(error);
            } catch (NoSuchMethodException error) {
                failures.add(new Failure(Kind.MISSING_METHOD, label, error));
            } catch (ReflectiveOperationException error) {
                failures.add(new Failure(Kind.INVOCATION, label, error));
            } catch (SecurityException error) {
                failures.add(new Failure(Kind.DENIED, label, error));
            } catch (LinkageError error) {
                failures.add(new Failure(Kind.LINKAGE, label, error));
            }
        }

        Class<?> load(String name) throws Failure { return type(name, loader); }

        Class<?> parameter(String name) throws Failure {
            return name.equals("boolean") ? boolean.class : name.equals("int") ? int.class
                    : name.equals("long") ? long.class : name.equals("void") ? void.class : load(name);
        }

        void method(String owner, String name, String... parameterNames) {
            check(owner + "." + name, () -> {
                Class<?>[] parameters = new Class<?>[parameterNames.length];
                for (int i = 0; i < parameters.length; i++) {
                    parameters[i] = parameter(parameterNames[i]);
                }
                requiredMethod(load(owner), name, parameters);
            });
        }

        void returns(String owner, String name, String returnType, String... parameterNames) {
            check(owner + "." + name + " return", () -> {
                Class<?>[] parameters = new Class<?>[parameterNames.length];
                for (int i = 0; i < parameters.length; i++) parameters[i] = parameter(parameterNames[i]);
                Method resolved = requiredMethod(load(owner), name, parameters);
                if (resolved.getReturnType() != parameter(returnType)) {
                    throw new Failure(Kind.SIGNATURE_MISMATCH, resolved + " return must be " + returnType, null);
                }
            });
        }

        void intConstant(String owner, String name, boolean declared) {
            check(owner + "." + name, () -> {
                Field resolved = field(load(owner), name, declared);
                if (resolved.getType() != int.class
                        || !java.lang.reflect.Modifier.isStatic(resolved.getModifiers())) {
                    throw new Failure(Kind.SIGNATURE_MISMATCH, resolved + " must be static int", null);
                }
            });
        }

        void optionalIntConstant(String owner, String name) {
            try {
                Field resolved = load(owner).getField(name);
                boolean valid = resolved.getType() == int.class
                        && java.lang.reflect.Modifier.isStatic(resolved.getModifiers());
                facts.add(owner + "." + name + (valid ? "=AVAILABLE_OPTIONAL" : "=INVALID_OPTIONAL_SIGNATURE"));
            } catch (NoSuchFieldException absent) {
                facts.add(owner + "." + name + "=ABSENT_OPTIONAL");
            } catch (Failure unavailable) {
                failures.add(unavailable);
            }
        }

        void optionalMethod(String owner, String name, Class<?> parameter) {
            optionalMethodReturning(owner, name, null, parameter);
        }

        void optionalMethodReturning(String owner, String name, Class<?> returnType, Class<?>... parameters) {
            try {
                Method method = AvfCapabilities.method(load(owner), name, parameters);
                if (returnType != null && method.getReturnType() != returnType)
                    throw new Failure(Kind.SIGNATURE_MISMATCH, method + " return", null);
                facts.add(owner + "." + name + "=AVAILABLE_OPTIONAL");
            } catch (NoSuchMethodException absent) {
                facts.add(owner + "." + name + "=ABSENT_OPTIONAL");
            } catch (Failure error) {
                failures.add(error);
            } catch (ReflectiveOperationException error) {
                failures.add(new Failure(Kind.INVOCATION, owner + "." + name, error));
            }
        }

        void permission(Object context, String permission) {
            check("permission." + permission, () -> {
                if (context == null) throw new Failure(Kind.DENIED, permission + " not checked: no Context", null);
                Object status = invoke(requiredMethod(load("android.content.Context"),
                        "checkSelfPermission", String.class), context, permission);
                if (!Integer.valueOf(0).equals(status)) {
                    throw new Failure(Kind.DENIED, permission + " check=" + status, null);
                }
            });
        }
    }

    static Snapshot commonPreflight(Object context) {
        return preflight(context, AvfCapabilities.class.getClassLoader(), false);
    }

    static Snapshot windowsPreflight(Object context) {
        return preflight(context, AvfCapabilities.class.getClassLoader(), true);
    }

    static String describe(Object context) {
        return commonPreflight(context).toString() + windowsPreflight(context).toString();
    }

    /** No VM creation, builder invocation, disk access or service lookup. */
    static Snapshot preflight(Object context, ClassLoader loader, boolean windows) {
        Discovery d = new Discovery(loader);
        String custom = AVF + "VirtualMachineCustomImageConfig";
        String image = custom + "$Builder";
        String config = AVF + "VirtualMachineConfig";
        String builder = config + "$Builder";
        d.check(image + " constructor", () -> constructor(d.load(image)));
        d.check(builder + " constructor", () -> constructor(d.load(builder), d.load("android.content.Context")));
        for (String name : new String[]{"setName", "setKernelPath"}) d.method(image, name, "java.lang.String");
        d.optionalMethod(image, "useNetwork", boolean.class);
        d.optionalMethod(image, "useAutoMemoryBalloon", boolean.class);
        d.returns(custom + "$Disk", "RWDisk", custom + "$Disk", "java.lang.String");
        d.optionalMethod(custom + "$Disk", "RODisk", String.class);
        d.method(image, "addDisk", custom + "$Disk");
        d.returns(image, "build", custom);
        d.optionalMethod(image, "setOsName", String.class);
        d.method(builder, "setProtectedVm", "boolean");
        d.method(builder, "setMemoryBytes", "long");
        if (windows) d.method(builder, "setCpuTopology", "int");
        else d.optionalMethod(builder, "setCpuTopology", int.class);
        d.method(builder, "setConsoleInputDevice", "java.lang.String");
        d.method(builder, "setCustomImageConfig", custom);
        d.returns(builder, "build", config);
        d.optionalIntConstant(config, "CPU_TOPOLOGY_ONE_CPU");
        d.optionalIntConstant(config, "CPU_TOPOLOGY_MATCH_HOST");
        if (!windows) {
            String manager = AVF + "VirtualMachineManager";
            String vm = AVF + "VirtualMachine";
            d.returns(manager, "getCapabilities", "int");
            d.intConstant(manager, "CAPABILITY_NON_PROTECTED_VM", false);
            d.returns(manager, "create", vm, "java.lang.String", config);
            d.returns(manager, "get", vm, "java.lang.String");
            d.returns(manager, "delete", "void", "java.lang.String");
            for(String name:new String[]{"run","stop"}) d.returns(vm,name,"void");
            d.returns(vm,"getStatus","int");
            for(String name:new String[]{"STATUS_RUNNING","STATUS_STOPPED","STATUS_DELETED"})
                d.intConstant(vm,name,false);
            d.returns(vm,"connectVsock","android.os.ParcelFileDescriptor","long");
            d.method(builder, "setDebugLevel", "int");
            d.method(builder, "setVmOutputCaptured", "boolean");
            d.optionalMethod(builder, "setVmConsoleInputSupported", boolean.class);
            d.optionalMethodReturning(config, "isVmConsoleInputSupported", boolean.class);
            d.optionalMethodReturning(vm, "getConsoleInput", java.io.OutputStream.class);
            d.returns(AVF + "VirtualMachine", "getConsoleOutput", "java.io.InputStream");
        } else {
            d.check(config + ".toVsRawConfig", () -> {
                Method raw = declaredMethod(d.load(config), "toVsRawConfig");
                if (raw.getReturnType() != d.load(BINDER + "VirtualMachineRawConfig")) {
                    throw new Failure(Kind.SIGNATURE_MISMATCH, raw.toString(), null);
                }
            });
            String owner = AVF + "VirtualizationService";
            d.check(owner + ".getInstance", () -> declaredMethod(d.load(owner), "getInstance"));
            d.check(owner + ".getBinder", () -> declaredMethod(d.load(owner), "getBinder"));
            String raw = BINDER + "VirtualMachineRawConfig";
            String parcel = BINDER + "VirtualMachineConfig";
            d.returns(parcel, "rawConfig", parcel, raw);
            try {
                Field input = optionalPublicArray(d.load(raw), "inputDevices", BINDER + "InputDevice");
                d.facts.add(raw + ".inputDevices=" + (input == null ? "ABSENT_OPTIONAL" : "AVAILABLE_OPTIONAL"));
            } catch (Failure failure) {
                d.failures.add(failure);
            }
            String pfd = "android.os.ParcelFileDescriptor";
            d.method(BINDER + "IVirtualizationService", "createVm", parcel, pfd, pfd, pfd, pfd);
            String vm = BINDER + "IVirtualMachine";
            for (String name : new String[]{"start", "stop"}) d.returns(vm, name, "void");
            d.returns(vm, "getState", "int");
            d.returns(vm, "connectVsock", pfd, "int");
            String callback = BINDER + "IVirtualMachineCallback";
            d.method(vm, "registerCallback", callback);
            d.method(callback + "$Stub", "asInterface", "android.os.IBinder");
            d.intConstant(callback + "$Stub", "TRANSACTION_onDied", true);
            d.intConstant(BINDER + "VirtualMachineState", "DEAD", false);
        }
        d.permission(context, "android.permission.MANAGE_VIRTUAL_MACHINE");
        d.permission(context, "android.permission.USE_CUSTOM_VIRTUAL_MACHINE");
        return new Snapshot(windows ? "WINDOWS_PRIVATE_BINDER_API" : "CUSTOM_NONPROTECTED_API", d.facts, d.failures);
    }
}
