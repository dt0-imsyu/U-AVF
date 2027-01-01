// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.content.pm.PackageManager;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/** Read-only inventory of the installed AVF module and the APIs visible to this app. */
record AvfApiSnapshot(String moduleVersion, String jarSha256, String dexStatus,
                      List<String> reflected, List<String> dex, List<String> optionalGaps) {
    private static final Path JAR = Path.of("/apex/com.android.virt/javalib/framework-virtualization.jar");
    private static final int MAX_DEX = 16 << 20;
    private static final String PUBLIC = "android.system.virtualmachine.";
    private static final String BINDER = "android.system.virtualizationservice.";
    private static final List<String> OWNERS = List.of(PUBLIC + "VirtualMachineManager",
            PUBLIC + "VirtualMachine", PUBLIC + "VirtualMachineConfig", PUBLIC + "VirtualMachineConfig$Builder",
            PUBLIC + "VirtualMachineCustomImageConfig", PUBLIC + "VirtualMachineCustomImageConfig$Builder",
            PUBLIC + "VirtualMachineCustomImageConfig$Disk", PUBLIC + "VirtualizationService",
            BINDER + "IVirtualizationService", BINDER + "IVirtualMachine", BINDER + "VirtualMachineRawConfig");

    private static volatile Set<String> cachedDexOwnerMethods;

    /**
     * Returns true when `owner.methodName` is declared in `/apex/com.android.virt/javalib/framework-virtualization.jar`.
     * Used to distinguish Android hidden-API reflection blocks from true API signature mismatches.
     */
    static boolean isDeclaredInFrameworkDex(Class<?> owner, String methodName) {
        if (owner == null || methodName == null) return false;
        String name = owner.getName();
        if (!name.startsWith(PUBLIC) && !name.startsWith(BINDER)) return false;
        Set<String> declared = dexOwnerMethods();
        String key = owner.descriptorString() + "->" + methodName;
        return declared.contains(key);
    }

    private static Set<String> dexOwnerMethods() {
        Set<String> existing = cachedDexOwnerMethods;
        if (existing != null) return existing;
        var methods = new TreeSet<String>();
        try {
            if (Files.isReadable(JAR)) {
                var signatures = new TreeSet<String>();
                try (var jar = new ZipFile(JAR.toFile())) {
                    var entries = jar.entries();
                    int count = 0;
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        if (!entry.getName().matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) continue;
                        if (++count > 8) break;
                        try (var in = jar.getInputStream(entry)) {
                            byte[] bytes = in.readNBytes(MAX_DEX + 1);
                            if (bytes.length <= MAX_DEX) collectDex(bytes, signatures);
                        }
                    }
                }
                for (String sig : signatures) {
                    int paren = sig.indexOf('(');
                    if (paren > 0) methods.add(sig.substring(0, paren));
                }
            }
        } catch (Exception ignored) {
            // Host JVM unit tests or devices without the APEX JAR simply return an empty set.
        }
        Set<String> frozen = Set.copyOf(methods);
        cachedDexOwnerMethods = frozen;
        return frozen;
    }

    static AvfApiSnapshot collect(Context context) {
        String version = "unavailable";
        try {
            var module = context.getPackageManager().getPackageInfo("com.android.virt", PackageManager.MATCH_APEX);
            version = module.getLongVersionCode() + "/" + String.valueOf(module.versionName);
        } catch (PackageManager.NameNotFoundException | SecurityException ignored) {}
        var visible = new TreeSet<String>();
        for (String owner : OWNERS) {
            try {
                Class<?> type = AvfCapabilities.type(owner);
                for (Method method : type.getDeclaredMethods()) {
                    var key = new StringBuilder(type.descriptorString()).append("->").append(method.getName()).append('(');
                    for (Class<?> parameter : method.getParameterTypes()) key.append(parameter.descriptorString());
                    visible.add(key.append(')').append(method.getReturnType().descriptorString()).toString());
                }
            } catch (AvfCapabilities.Failure | SecurityException | LinkageError ignored) {}
        }
        String sha = "";
        String status = "unavailable";
        var signatures = new TreeSet<String>();
        try {
            sha = fileHash();
            try (var jar = new ZipFile(JAR.toFile())) {
                var entries = jar.entries();
                int count = 0;
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!entry.getName().matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) continue;
                    if (++count > 8) throw new IOException("Too many DEX entries");
                    try (var in = jar.getInputStream(entry)) {
                        byte[] bytes = in.readNBytes(MAX_DEX + 1);
                        if (bytes.length > MAX_DEX) throw new IOException("DEX exceeds inventory limit");
                        collectDex(bytes, signatures);
                    }
                }
                status = count == 0 ? "no-dex" : "available";
            }
        } catch (Exception error) {
            status = (sha.isEmpty() ? "jar:" : "dex:") + error.getClass().getSimpleName();
            signatures.clear();
        }
        var gaps = new TreeSet<String>();
        for (String stage : List.of("UART", "OPTIONAL")) {
            var capabilities = AvfCapabilities.transportPreflight(AvfApiSnapshot.class.getClassLoader(), false, stage);
            for (String fact : capabilities.facts) {
                if (fact.contains("=UNAVAILABLE_OPTIONAL") || fact.contains("=ABSENT_OPTIONAL")
                        || fact.contains("=INVALID_OPTIONAL")) gaps.add(fact);
            }
        }
        return new AvfApiSnapshot(version, sha, status, List.copyOf(visible), List.copyOf(signatures), List.copyOf(gaps));
    }

    private static String fileHash() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(JAR)) {
            byte[] buffer = new byte[16384];
            long length = 0;
            for (int n; (n = input.read(buffer)) != -1;) {
                length += n;
                if (length > 64L << 20) throw new IOException("AVF JAR exceeds inventory limit");
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    String text() {
        var missing = new TreeSet<>(dex);
        missing.removeAll(reflected);
        var reflectionOnly = new TreeSet<>(reflected);
        reflectionOnly.removeAll(dex);
        return "AVF module=" + moduleVersion + "\nJAR_SHA256=" + jarSha256 + "\nDEX=" + dexStatus
                + "\nReflection:\n" + String.join("\n", reflected) + "\nDEX declarations:\n"
                + String.join("\n", dex) + "\nOptional API gaps:\n" + String.join("\n", optionalGaps)
                + ("available".equals(dexStatus)
                ? "\nDEX only:\n" + String.join("\n", missing)
                + "\nReflection only:\n" + String.join("\n", reflectionOnly) : "") + "\n";
    }

    static void collectDex(byte[] bytes, Set<String> out) throws IOException {
        var b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.length < 112 || b.getInt(0) != 0x0a786564 || b.getInt(40) != 0x12345678
                || b.getInt(32) != bytes.length) throw new IOException("Unsupported DEX header");
        var strings = new String[table(b, 56, 4)];
        var types = new String[table(b, 64, 4)];
        int stringsAt = b.getInt(60), typesAt = b.getInt(68);
        for (int i = 0; i < types.length; i++) types[i] = string(b, strings, stringsAt, b.getInt(typesAt + 4 * i));
        int protos = table(b, 72, 12), protoAt = b.getInt(76);
        int methods = table(b, 88, 8), methodAt = b.getInt(92);
        int classes = table(b, 96, 32), classesAt = b.getInt(100);
        for (int i = 0; i < classes; i++) {
            int row = classesAt + i * 32;
            int type = b.getInt(row);
            String owner = types[type];
            if (!OWNERS.contains(owner.substring(1, owner.length() - 1).replace('/', '.'))) continue;
            int start = b.getInt(row + 24);
            if (start == 0) continue;
            var data = b.duplicate().position(start);
            int fields = Math.addExact(uleb(data), uleb(data));
            int direct = uleb(data), virtual = uleb(data);
            for (int f = 0; f < fields; f++) { uleb(data); uleb(data); }
            for (int count : new int[]{direct, virtual}) {
                if (count > methods) throw new IOException("Invalid DEX method count");
                int index = 0;
                for (int j = 0; j < count; j++) {
                    index = Math.addExact(index, uleb(data));
                    uleb(data);
                    uleb(data);
                    if (index >= methods) throw new IOException("Invalid DEX method index");
                    int id = methodAt + index * 8;
                    if (Short.toUnsignedInt(b.getShort(id)) != type) throw new IOException("Invalid DEX method owner");
                    int proto = Short.toUnsignedInt(b.getShort(id + 2));
                    if (proto >= protos) throw new IOException("Invalid DEX prototype");
                    String name = string(b, strings, stringsAt, b.getInt(id + 4));
                    if (name.startsWith("<")) continue;
                    int p = protoAt + proto * 12;
                    var key = new StringBuilder(owner).append("->").append(name).append('(');
                    int args = b.getInt(p + 8);
                    if (args != 0) {
                        int n = b.getInt(args);
                        if (n < 0 || n > 256 || args + 4L + 2L * n > bytes.length)
                            throw new IOException("Invalid DEX parameter list");
                        for (int k = 0; k < n; k++) key.append(types[Short.toUnsignedInt(b.getShort(args + 4 + k * 2))]);
                    }
                    out.add(key.append(')').append(types[b.getInt(p + 4)]).toString());
                }
            }
        }
    }

    private static int table(ByteBuffer b, int header, int width) throws IOException {
        int count = b.getInt(header), offset = b.getInt(header + 4);
        if (count < 0 || offset < 0 || offset + (long) count * width > b.capacity())
            throw new IOException("Invalid DEX table");
        return count;
    }

    private static String string(ByteBuffer b, String[] cache, int table, int index) throws IOException {
        if (cache[index] != null) return cache[index];
        var data = b.duplicate().position(b.getInt(table + index * 4));
        int size = uleb(data);
        if (size > 4096) throw new IOException("DEX identifier exceeds inventory limit");
        var result = new StringBuilder(size);
        for (int ch; (ch = Byte.toUnsignedInt(data.get())) != 0;) {
            if (result.length() >= size || ch > 127) throw new IOException("Unsupported DEX identifier");
            result.append((char) ch);
        }
        return cache[index] = result.toString();
    }

    private static int uleb(ByteBuffer b) throws IOException {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int next = Byte.toUnsignedInt(b.get());
            if (shift == 28 && next > 7) break;
            value |= (next & 127) << shift;
            if (next < 128) return value;
        }
        throw new IOException("Invalid DEX ULEB128");
    }
}
