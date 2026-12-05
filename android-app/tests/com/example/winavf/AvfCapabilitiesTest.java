// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.tools.ToolProvider;

/** Host-only API fixtures. No device, VM, disks or platform services are used. */
public final class AvfCapabilitiesTest {
    private static int assertions;

    public static final class Absent {
        public void required(boolean enabled) {}
    }

    public static class ConsoleWithoutDebugLevel {
        boolean output;
        boolean input;
        public void setVmOutputCaptured(boolean enabled) { output = enabled; }
        public void setVmConsoleInputSupported(boolean enabled) { input = enabled; }
    }

    public static final class ConsoleWithDebugLevel extends ConsoleWithoutDebugLevel {
        int debugLevel;
        public void setDebugLevel(int level) { debugLevel = level; }
    }

    public static final class InputArrays {
        public String[] inputDevices;
        public final String[] immutable = {};
        private String[] hidden;
    }

    public static final class Builder {
        Object last;
        public Builder setOsName(String name) { last = name; return this; }
        public void primitive(boolean value) { last = value; }
        public void boxed(Boolean value) { last = value; }
        public void number(long value) { last = value; }
        public Object build() { return this; }
        public void throwsMissing(String value) throws NoSuchMethodException {
            throw new NoSuchMethodException("inside existing method");
        }
        public void denied(String value) { throw DENIED; }
        public void broken(String value) { throw BROKEN; }
    }

    private static final SecurityException DENIED = new SecurityException("permission refused");
    private static final IllegalStateException BROKEN = new IllegalStateException("builder rejected value");

    private interface Action { void run() throws Exception; }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }

    private static AvfCapabilities.Failure failure(AvfCapabilities.Kind kind, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected " + kind);
        } catch (AvfCapabilities.Failure result) {
            check(result.kind == kind, "Expected " + kind + ", got " + result);
            return result;
        }
    }

    public static void main(String[] arguments) throws Exception {
        Builder builder = new Builder();
        check(!AvfCapabilities.optional(new Absent(), "setOsName", String.class, "x"), "absent optional");
        var limitedConsole = new ConsoleWithoutDebugLevel();
        AvfConfigAdapter.configureConsoleCapture(limitedConsole, true);
        check(!limitedConsole.output && !limitedConsole.input, "capture requires a callable debug setter");
        var fullConsole = new ConsoleWithDebugLevel();
        AvfConfigAdapter.configureConsoleCapture(fullConsole, true);
        check(fullConsole.debugLevel == 1 && fullConsole.output && fullConsole.input,
                "available debug setter preserves Ubuntu console capture");
        check(!AvfCapabilities.clearRawInputDevices(new Absent()), "absent inputDevices keeps raw defaults");
        check(AvfCapabilities.optionalPublicArray(InputArrays.class, "inputDevices", String.class.getName()) != null,
                "visible matching inputDevices");
        check(AvfCapabilities.optionalPublicArray(InputArrays.class, "hidden", String.class.getName()) == null,
                "non-public field is not accessed");
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.optionalPublicArray(InputArrays.class, "immutable", String.class.getName()));
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.clearRawInputDevices(new InputArrays()));
        check(AvfCapabilities.optional(builder, "setOsName", String.class, "x"), "present optional");
        check("x".equals(builder.last), "optional was invoked");
        check(AvfCapabilities.required(builder, "build") == builder, "required no-argument invocation");
        failure(AvfCapabilities.Kind.MISSING_METHOD,
                () -> AvfCapabilities.required(new Absent(), "useNetwork", boolean.class, true));
        AvfCapabilities.Failure invocation = failure(AvfCapabilities.Kind.INVOCATION,
                () -> AvfCapabilities.optional(builder, "broken", String.class, "x"));
        check(invocation.getCause() == BROKEN, "real invocation cause retained");
        AvfCapabilities.Failure denied = failure(AvfCapabilities.Kind.DENIED,
                () -> AvfCapabilities.optional(builder, "denied", String.class, "x"));
        check(denied.getCause() == DENIED, "real permission cause retained");
        AvfCapabilities.Failure inside = failure(AvfCapabilities.Kind.INVOCATION,
                () -> AvfCapabilities.optional(builder, "throwsMissing", String.class, "x"));
        check(inside.getCause() instanceof NoSuchMethodException, "target missing exception is not optional");
        AvfCapabilities.required(builder, "primitive", boolean.class, true);
        check(Boolean.TRUE.equals(builder.last), "primitive exact");
        AvfCapabilities.required(builder, "boxed", Boolean.class, false);
        check(Boolean.FALSE.equals(builder.last), "boxed exact");
        check(!AvfCapabilities.optional(builder, "boxed", boolean.class, true), "wrong optional signature leaves default");
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.required(builder, "primitive", Boolean.class, true));
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.required(builder, "primitive", boolean.class, null));
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.required(builder, "number", long.class, Integer.valueOf(1)));
        AvfCapabilities.required(builder, "number", long.class, 1L);
        check(Long.valueOf(1).equals(builder.last), "no unsafe numeric widening");
        var constructor = failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.constructor(Builder.class, String.class));
        check(constructor.owner.equals(Builder.class.getName()) && constructor.member.equals("<init>")
                && constructor.signature.equals("(java.lang.String)") && constructor.overloads.contains("()"),
                "constructor identity and visible signatures retained");
        check(invocation.targetInvoked && !constructor.targetInvoked,
                "reflection failure and invoked method failure remain distinguishable");
        failure(AvfCapabilities.Kind.SIGNATURE_MISMATCH,
                () -> AvfCapabilities.field(Builder.class, "MISSING", false));
        failure(AvfCapabilities.Kind.DENIED,
                () -> AvfCapabilities.declaredMethod(String.class, "coder"));
        failure(AvfCapabilities.Kind.MISSING_CLASS,
                () -> AvfCapabilities.type("absent.framework.Class", getLoader()));
        ClassLoader rejected = new ClassLoader(null) {
            @Override protected Class<?> loadClass(String name, boolean resolve) {
                throw new SecurityException("hidden API rejected");
            }
        };
        failure(AvfCapabilities.Kind.DENIED, () -> AvfCapabilities.type("hidden.Api", rejected));
        ClassLoader unlinked = new ClassLoader(null) {
            @Override protected Class<?> loadClass(String name, boolean resolve) {
                throw new NoClassDefFoundError("dependency unavailable");
            }
        };
        failure(AvfCapabilities.Kind.LINKAGE, () -> AvfCapabilities.type("broken.Api", unlinked));
        AvfCapabilities.Snapshot unavailable = AvfCapabilities.preflight(null, getLoader(), false);
        check(!unavailable.available(), "missing framework cannot pass");
        failure(AvfCapabilities.Kind.MISSING_CLASS, unavailable::requireAvailable);
        check(unavailable.toString().contains("NOT_HARDWARE_PASS"), "report not hardware evidence");
        fixturePreflight("available");
        fixturePreflight("missing-network");
        fixturePreflight("missing-cpu-setter");
        fixturePreflight("boxed-network");
        fixturePreflight("wrong-private-return");
        fixturePreflight("missing-state-class");
        fixturePreflight("missing-uart");
        fixturePreflight("boxed-uart");
        fixturePreflight("missing-console");
        fixturePreflight("missing-vsock");
        System.out.println("AvfCapabilitiesTest: " + assertions + " assertions passed");
    }

    private static ClassLoader getLoader() { return AvfCapabilitiesTest.class.getClassLoader(); }

    private static void fixturePreflight(String variant) throws Exception {
        // Each fixture has a fresh output directory, never compiled into the repository.
        Path root = Files.createTempDirectory("uavf-api-fixtures-");
        Map<String, String> sources = fixtures();
        if (variant.equals("missing-network")) {
            String name = "android.system.virtualmachine.VirtualMachineCustomImageConfig";
            sources.put(name, sources.get(name).replace("public void useNetwork(boolean x) {}", ""));
        } else if (variant.equals("missing-cpu-setter")) {
            String name = "android.system.virtualmachine.VirtualMachineConfig";
            sources.put(name, sources.get(name).replace("public void setCpuTopology(int x) {}", ""));
        } else if (variant.equals("boxed-network")) {
            String name = "android.system.virtualmachine.VirtualMachineCustomImageConfig";
            sources.put(name, sources.get(name).replace("useNetwork(boolean x)", "useNetwork(Boolean x)"));
        } else if (variant.equals("wrong-private-return")) {
            String name = "android.system.virtualmachine.VirtualMachineConfig";
            sources.put(name, sources.get(name).replace(
                    "android.system.virtualizationservice.VirtualMachineRawConfig toVsRawConfig()",
                    "Object toVsRawConfig()"));
        } else if (variant.equals("missing-state-class")) {
            sources.remove("android.system.virtualizationservice.VirtualMachineState");
        } else if (variant.endsWith("-uart")) {
            String name = "android.system.virtualmachine.VirtualMachineConfig";
            sources.put(name, sources.get(name).replace("public void setConsoleInputDevice(String x) {}",
                    variant.equals("boxed-uart") ? "public void setConsoleInputDevice(Integer x) {}" : ""));
        } else if (variant.equals("missing-console") || variant.equals("missing-vsock")) {
            String name = "android.system.virtualmachine.VirtualMachine";
            String method = variant.equals("missing-console")
                    ? "public java.io.InputStream getConsoleOutput() { throw new AssertionError(); }"
                    : "public android.os.ParcelFileDescriptor connectVsock(long port) { throw new AssertionError(); }";
            sources.put(name, sources.get(name).replace(method, ""));
        }
        ArrayList<String> args = new ArrayList<>();
        args.add("-d"); args.add(root.toString());
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = root.resolve(source.getKey().replace('.', '/') + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
            args.add(file.toString());
        }
        check(ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(new String[0])) == 0,
                "fixture compilation");
        System.clearProperty("uavf.test.framework.initialized");
        // Do not inherit android.jar's abstract/stub Context instead of this fixture.
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Object context = Class.forName("android.content.Context", true, loader).getConstructor().newInstance();
            AvfCapabilities.Snapshot common = AvfCapabilities.preflight(context, loader, false);
            AvfCapabilities.Snapshot windows = AvfCapabilities.preflight(context, loader, true);
            AvfCapabilities.Snapshot options = AvfCapabilities.transportPreflight(loader, false, "OPTIONAL");
            AvfCapabilities.Snapshot uart = AvfCapabilities.transportPreflight(loader, false, "UART");
            if (variant.endsWith("-uart")) {
                check(common.available() && windows.available() && uart.available(), "default UART permits VM creation");
                check(uart.facts.stream().anyMatch(f -> f.contains("setConsoleInputDevice=")
                        && f.contains(variant.equals("boxed-uart") ? "SIGNATURE_MISMATCH" : "ABSENT_OPTIONAL")), uart.toString());
            } else if (variant.equals("missing-console") || variant.equals("missing-vsock")) {
                check(common.available() && windows.available(), "missing transport does not gate creation");
                var transport = variant.equals("missing-console") ? uart
                        : AvfCapabilities.transportPreflight(loader, false, "VSOCK");
                check(!transport.available() && transport.failures.get(0).kind == AvfCapabilities.Kind.MISSING_METHOD,
                        transport.toString());
            } else if (variant.equals("missing-network")) {
                check(common.available() && windows.available(), "missing network does not prevent an offline guest");
                check(options.facts.stream().anyMatch(f -> f.contains("useNetwork=ABSENT_OPTIONAL")),
                        "offline-only capability is reported");
            } else if (variant.equals("missing-cpu-setter")) {
                check(common.available(), "disposable one-CPU guest can verify the platform default");
                check(windows.available() && options.facts.stream().anyMatch(f -> f.contains("setCpuTopology=ABSENT_OPTIONAL")),
                        "AVF default topology permits Windows creation");
            } else if (variant.equals("boxed-network")) {
                check(common.available() && windows.available(), "unusable optional network cannot gate creation");
                check(options.facts.stream().anyMatch(f -> f.contains("useNetwork=") && f.contains("SIGNATURE_MISMATCH")),
                        "boxed network signature mismatch classified");
            } else if (variant.equals("wrong-private-return")) {
                check(common.available(), "common API is independent of private Binder return type");
                check(!windows.available(), "wrong private raw return fails Windows discovery");
                check(windows.failures.stream().anyMatch(f -> f.kind == AvfCapabilities.Kind.SIGNATURE_MISMATCH),
                        "private method return mismatch classified");
            } else if (variant.equals("missing-state-class")) {
                check(common.available(), "common API is independent of private state class");
                check(windows.available(), "missing private state does not gate creation");
                check(AvfCapabilities.transportPreflight(loader, true, "START").failures.stream().anyMatch(f -> f.kind == AvfCapabilities.Kind.MISSING_CLASS),
                        "private class absence classified");
            } else {
                check(common.available(), common.toString());
                check(windows.available(), windows.toString());
                check(options.facts.stream().anyMatch(f -> f.contains("setOsName=ABSENT_OPTIONAL")),
                        "optional absence is reported without failing preflight");
                common.requireAvailable();
                windows.requireAvailable();
                check(System.getProperty("uavf.test.framework.initialized") == null,
                        "discovery does not initialize AVF or contact its service");
                System.setProperty("uavf.test.permission.denied", "true");
                try {
                    AvfCapabilities.Snapshot permission = AvfCapabilities.preflight(context, loader, true);
                    check(!permission.available(), "denied permissions fail preflight");
                    check(permission.failures.stream().allMatch(f -> f.kind == AvfCapabilities.Kind.DENIED),
                            "permissions classified separately from API absence");
                } finally {
                    System.clearProperty("uavf.test.permission.denied");
                }
            }
        }
    }

    private static Map<String, String> fixtures() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("android.content.Context", """
                package android.content;
                public class Context {
                    public int checkSelfPermission(String p) {
                        return Boolean.getBoolean("uavf.test.permission.denied") ? -1 : 0;
                    }
                }
                """);
        sources.put("android.os.ParcelFileDescriptor", "package android.os; public class ParcelFileDescriptor {}");
        sources.put("android.os.IBinder", "package android.os; public interface IBinder {}");
        sources.put("android.system.virtualmachine.VirtualMachineCustomImageConfig", """
                package android.system.virtualmachine;
                public class VirtualMachineCustomImageConfig {
                    static { System.setProperty("uavf.test.framework.initialized", "custom"); }
                    public static class Disk {
                        public static Disk RWDisk(String p) { throw new AssertionError("disk factory invoked"); }
                        public static Disk RODisk(String p) { throw new AssertionError("disk factory invoked"); }
                    }
                    public static class Builder {
                        public Builder() { throw new AssertionError("image builder instantiated"); }
                        public void setName(String x) {}
                        public void setKernelPath(String x) {}
                        public void useNetwork(boolean x) {}
                        public void useAutoMemoryBalloon(boolean x) {}
                        public void addDisk(Disk x) {}
                        public VirtualMachineCustomImageConfig build() { throw new AssertionError(); }
                    }
                }
                """);
        sources.put("android.system.virtualmachine.VirtualMachineConfig", """
                package android.system.virtualmachine;
                public class VirtualMachineConfig {
                    static { System.setProperty("uavf.test.framework.initialized", "config"); }
                    public static int CPU_TOPOLOGY_ONE_CPU = 0, CPU_TOPOLOGY_MATCH_HOST = 1;
                    public boolean isVmConsoleInputSupported() { return true; }
                    private android.system.virtualizationservice.VirtualMachineRawConfig toVsRawConfig() {
                        throw new AssertionError("raw config invoked");
                    }
                    public static class Builder {
                        public Builder(android.content.Context context) { throw new AssertionError("VM builder instantiated"); }
                        public void setProtectedVm(boolean x) {}
                        public void setMemoryBytes(long x) {}
                        public void setCpuTopology(int x) {}
                        public void setConsoleInputDevice(String x) {}
                        public void setCustomImageConfig(VirtualMachineCustomImageConfig x) {}
                        public void setDebugLevel(int x) {}
                        public void setVmOutputCaptured(boolean x) {}
                        public void setVmConsoleInputSupported(boolean x) {}
                        public VirtualMachineConfig build() { throw new AssertionError(); }
                    }
                }
                """);
        sources.put("android.system.virtualmachine.VirtualMachine", """
                package android.system.virtualmachine;
                public class VirtualMachine {
                    public static final int STATUS_RUNNING=1, STATUS_STOPPED=0, STATUS_DELETED=2;
                    public void run() { throw new AssertionError("VM launched"); }
                    public void stop() { throw new AssertionError("VM stopped"); }
                    public int getStatus() { throw new AssertionError("VM queried"); }
                    public android.os.ParcelFileDescriptor connectVsock(long port) { throw new AssertionError(); }
                    public java.io.OutputStream getConsoleInput() { throw new AssertionError(); }
                    public java.io.InputStream getConsoleOutput() { throw new AssertionError(); }
                }
                """);
        sources.put("android.system.virtualmachine.VirtualMachineManager", """
                package android.system.virtualmachine;
                public class VirtualMachineManager {
                    public static final int CAPABILITY_NON_PROTECTED_VM=2;
                    public int getCapabilities() { throw new AssertionError("service contacted"); }
                    public VirtualMachine create(String name,VirtualMachineConfig config) { throw new AssertionError(); }
                    public VirtualMachine get(String name) { throw new AssertionError(); }
                    public void delete(String name) { throw new AssertionError(); }
                }
                """);
        sources.put("android.system.virtualmachine.VirtualizationService", """
                package android.system.virtualmachine;
                public class VirtualizationService {
                    static { System.setProperty("uavf.test.framework.initialized", "service"); }
                    private static VirtualizationService getInstance() { throw new AssertionError("service contacted"); }
                    private Object getBinder() { throw new AssertionError("service contacted"); }
                }
                """);
        sources.put("android.system.virtualizationservice.InputDevice",
                "package android.system.virtualizationservice; public class InputDevice {}");
        sources.put("android.system.virtualizationservice.VirtualMachineRawConfig", """
                package android.system.virtualizationservice;
                public class VirtualMachineRawConfig { public InputDevice[] inputDevices; }
                """);
        sources.put("android.system.virtualizationservice.VirtualMachineConfig", """
                package android.system.virtualizationservice;
                public class VirtualMachineConfig {
                    public static VirtualMachineConfig rawConfig(VirtualMachineRawConfig raw) { throw new AssertionError(); }
                }
                """);
        sources.put("android.system.virtualizationservice.IVirtualizationService", """
                package android.system.virtualizationservice;
                import android.os.ParcelFileDescriptor;
                public interface IVirtualizationService {
                    IVirtualMachine createVm(VirtualMachineConfig config, ParcelFileDescriptor a,
                            ParcelFileDescriptor b, ParcelFileDescriptor c, ParcelFileDescriptor d);
                }
                """);
        sources.put("android.system.virtualizationservice.IVirtualMachine", """
                package android.system.virtualizationservice;
                public interface IVirtualMachine {
                    void start(); void stop(); int getState();
                    android.os.ParcelFileDescriptor connectVsock(int port);
                    void registerCallback(IVirtualMachineCallback callback);
                }
                """);
        sources.put("android.system.virtualizationservice.IVirtualMachineCallback", """
                package android.system.virtualizationservice;
                public interface IVirtualMachineCallback {
                    class Stub {
                        private static int TRANSACTION_onDied = 1;
                        public static IVirtualMachineCallback asInterface(android.os.IBinder binder) {
                            throw new AssertionError("callback bound");
                        }
                    }
                }
                """);
        sources.put("android.system.virtualizationservice.VirtualMachineState", """
                package android.system.virtualizationservice;
                public class VirtualMachineState { public static int DEAD = 2; }
                """);
        return sources;
    }
}
