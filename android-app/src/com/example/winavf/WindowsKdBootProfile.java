package com.example.winavf;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

/** In-memory bootstrap for verified WinPE kernels. The caller holds a KD stop. */
final class WindowsKdBootProfile {
    private static final int HEADER_PAGE_BYTES = 4096;
    private static final int PE_PREFIX_BYTES = 84;
    private static final int WRITE_CHUNK_BYTES = 32;
    private static final int CACHE_MAGIC = 0x55414B44; // UAKD
    private static final int CACHE_VERSION = 1;
    private static volatile File cacheFile;

    static void setCacheDir(File dir) {
        if (dir != null) cacheFile = new File(dir, "kd-kernel-cache-v1.dat");
    }

    private static File resolveCacheFile() {
        File f = cacheFile;
        if (f != null) return f;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof android.content.Context ctx) {
                File dir = ctx.getNoBackupFilesDir();
                if (dir != null) {
                    f = new File(dir, "kd-kernel-cache-v1.dat");
                    cacheFile = f;
                    return f;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    interface StoppedMemory {
        byte[] read(long address, int size) throws IOException;
        void write(long address, byte[] data) throws IOException;
        default void recoverWrite(long address, byte[] before, byte[] after,
                                  SocketTimeoutException failure) throws IOException {
            throw failure;
        }
    }

    enum Build { WINPE_6584, WINPE_9457, DYNAMIC }

    record Patch(int rva, byte[] before, byte[] after) {}
    record Anchor(int rva, byte[] expected) {}
    record Resolved(Build build, WindowsKdSmpBootstrap.Plan smpPlan, String summary) {}
    private record Profile(Build build, int peOffset, int timestamp, int imageSize, Anchor[] anchors, Patch[] patches) {}

    // Derived from prepare-native-kd-adapters.py and checked against the WinPE PASS capture.
    private static final Profile WINPE_6584 = new Profile(Build.WINPE_6584, 0x120, 0xbadfd933, 0x124a000, new Anchor[] {
        anchor(0x49bc4c, "08c57039"),
        anchor(0x49bc60, "08e17039"),
        anchor(0x49bc70, "08c97039"),
        anchor(0x2ba430, "7f2303d5f353bba9"),
        anchor(0x2fbfa0, "7f2303d5f30f1ff8"),
    }, new Patch[] {
        patch(0xc03c31, "0c", "08"),
        patch(0xc03c32, "0f", "0b"),
        patch(0xc03c38, "14", "10"),
        zeroCave(0x665b20, "102c00129402100bf53c00d0f1d7f817"),
        patch(0x49baec, "554b0090", "0d280714"),
        patch(0x49bacc, "1f054071", "1f010471"),
        zeroCave(0x665b00, "30e33bd59000003610fa7e9230e31bd5df3f03d57fb7ee17"),
        patch(0x213968, "eaffff17", "66481114"),
        zeroCave(0x665c40, "7f2303d5fd7bbca9f35301a9e00702a9fd030091f30300aaf40301aa689240b9"
                + "1f0d0072c1050054689640b9087d1a53680000341f6100712105005460a640f9e1c30091020080d2"
                + "f2eafe9780040034e83340b909691b120aa093526aa7ba723f010a6bc10300540811001249e03bd5"
                + "1f490071820000546a820291497928f80f000014c00000541f750071c20000540a4d0051897a2af8"
                + "09000014699a00f907000014a00000541f79007181000054699e00f90200001469a200f90b9e3bd5"
                + "68a640f90811009168a600f9f35341a9fd7bc4a8ff2303d5c0035fd6e00742a9f35341a9fd7bc4a8"
                + "ff2303d57f2303d5c151f117"),
        patch(0x2ba430, "7f2303d5", "04ae0e14"),
        patch(0x2fbfa0, "7f2303d5", "c0035fd6"),
    });

    // WinPE 26100.9457 from the English Windows 11 ARM64 26H2 ISO.
    // The installer gate stays closed until this profile completes Setup on hardware.
    private static final Profile WINPE_9457 = new Profile(Build.WINPE_9457, 0x120, 0x409ce488, 0x124a000,
            new Anchor[] {
                anchor(0x497b78, "7f2303d5f353bda9"),
                anchor(0x497bc0, "ab9a44f9"),
                anchor(0x2b69a0, "7f2303d5f353bba9"),
                anchor(0x2f7b50, "7f2303d5f30f1ff8"),
                anchor(0x62de20, "230080d2845582d2"),
            }, new Patch[] {
                patch(0xc03c31, "0c", "08"),
                patch(0xc03c38, "0f", "0b"),
                patch(0xc03c39, "14", "10"),
                zeroCave(0x62e780, "102c00129402100bb53e00d00da5f917"),
                patch(0x497bbc, "754b00b0", "f15a0614"),
                patch(0x497b9c, "1f054071", "1f010471"),
                zeroCave(0x62e760, "30e33bd59000003610fa7e9230e31bd5df3f03d57398ef17"),
                patch(0x214998, "eaffff17", "72671014"),
                zeroCave(0x62e800, "7f2303d5fd7bbca9f35301a9e00702a9fd030091f30300aaf40301aa689240b9"
                        + "1f0d0072c1050054689640b9087d1a53680000341f6100712105005460a640f9e1c30091020080d2"
                        + "76fdff9780040034e83340b909691b120aa093526aa7ba723f010a6bc10300540811001249e03bd5"
                        + "1f490071820000546a820291497928f80f000014c00000541f750071c20000540a4d0051897a2af8"
                        + "09000014699a00f907000014a00000541f79007181000054699e00f90200001469a200f90b9e3bd5"
                        + "68a640f90811009168a600f9f35341a9fd7bc4a8ff2303d5c0035fd6e00742a9f35341a9fd7bc4a8"
                        + "ff2303d57f2303d52d20f217"),
                patch(0x2b69a0, "7f2303d5", "98df0d14"),
                patch(0x2f7b50, "7f2303d5", "c0035fd6"),
            });

    private WindowsKdBootProfile() {}

    static Build apply(StoppedMemory memory, long base, long stoppedPc) throws IOException {
        return apply(memory, base, stoppedPc, false).build();
    }

    static Resolved apply(StoppedMemory memory, long base, long stoppedPc, boolean needSmp) throws IOException {
        if ((base >>> 48) != 0xffff || (base & 4095) != 0 || Long.compareUnsigned(stoppedPc, base) < 0) {
            throw new IOException("Windows KD is not stopped in the pinned kernel image");
        }
        // e_lfanew varies between updates. Keep both reads in the first mapped page.
        byte[] dos = memory.read(base, 64);
        if (dos.length != 64 || WindowsKdWire.littleEndian(dos).getShort(0) != 0x5a4d) {
            throw new IOException("Unexpected Windows kernel header");
        }
        int offset = WindowsKdWire.littleEndian(dos).getInt(60);
        if (offset < dos.length || offset > HEADER_PAGE_BYTES - PE_PREFIX_BYTES) {
            throw new IOException("Windows kernel PE offset outside header page");
        }
        byte[] pe = memory.read(base + offset, PE_PREFIX_BYTES);
        if (pe.length != PE_PREFIX_BYTES) {
            throw new IOException("Truncated Windows kernel PE header");
        }
        var header = WindowsKdWire.littleEndian(pe);
        if (header.getInt(0) != 0x00004550 || Short.toUnsignedInt(header.getShort(4)) != 0xaa64
                || Short.toUnsignedInt(header.getShort(20)) < PE_PREFIX_BYTES - 24
                || header.getShort(24) != 0x20b) {
            throw new IOException("Windows guest did not expose an ARM64 PE kernel");
        }
        int timestamp = header.getInt(8);
        int imageSize = header.getInt(80);
        if (Long.compareUnsigned(stoppedPc - base, Integer.toUnsignedLong(imageSize)) >= 0) {
            throw new IOException("Windows KD is not stopped in the pinned kernel image");
        }
        Profile profile = knownProfile(offset, timestamp, imageSize);
        Anchor[] anchors;
        Patch[] patches;
        Build build;
        WindowsKdSmpBootstrap.Plan smpPlan;
        String summary;
        boolean saveToCache = false;
        if (profile != null) {
            build = profile.build();
            anchors = profile.anchors();
            patches = profile.patches();
            smpPlan = needSmp ? WindowsKdSmpBootstrap.planFor(build) : null;
            summary = "Matched pinned ARM64 kernel profile " + build;
        } else {
            CachedPlan cached = loadCache(offset, timestamp, imageSize, needSmp);
            if (cached != null && verifyPreflight(memory, base, cached.anchors(), cached.patches())) {
                build = Build.DYNAMIC;
                anchors = cached.anchors();
                patches = cached.patches();
                smpPlan = cached.smpPlan();
                summary = String.format(Locale.ROOT,
                        "Matched cached ARM64 kernel profile pe=0x%x ts=0x%08x size=0x%x smp=%s",
                        offset, timestamp, imageSize, needSmp);
            } else {
                if (cached != null) {
                    android.util.Log.w("UAVF-KD", "Cached kernel profile failed preflight; rescanning dynamically");
                    deleteCache();
                }
                var dynamic = WindowsKdKernelResolver.resolve(memory, base, offset, imageSize, needSmp);
                build = Build.DYNAMIC;
                anchors = dynamic.anchors();
                patches = dynamic.patches();
                smpPlan = dynamic.smpPlan();
                summary = dynamic.summary();
                saveToCache = true;
            }
        }
        if (profile != null || saveToCache) {
            for (Anchor anchor : anchors) expect(memory, base + anchor.rva(), anchor.expected());
            // Preflight every patch before the first write. Any failure leaves the guest stopped.
            for (Patch patch : patches) expect(memory, base + patch.rva, patch.before);
        }
        if (saveToCache) {
            saveCache(offset, timestamp, imageSize, needSmp, anchors, patches, smpPlan);
        }
        for (Patch patch : patches) {
            applyPatch(memory, base, patch);
        }
        return new Resolved(build, smpPlan, summary);
    }

    private record CachedPlan(Anchor[] anchors, Patch[] patches, WindowsKdSmpBootstrap.Plan smpPlan) {}

    private static boolean verifyPreflight(StoppedMemory memory, long base, Anchor[] anchors, Patch[] patches) {
        try {
            for (Anchor anchor : anchors) expect(memory, base + anchor.rva(), anchor.expected());
            for (Patch patch : patches) expect(memory, base + patch.rva, patch.before);
            return true;
        } catch (IOException mismatch) {
            return false;
        }
    }

    private static void deleteCache() {
        File f = resolveCacheFile();
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static void writeInsn(DataOutputStream out, WindowsKdSmpBootstrap.Instruction insn) throws IOException {
        out.writeInt(insn.rva());
        out.writeUTF(insn.bytes());
    }

    private static WindowsKdSmpBootstrap.Instruction readInsn(DataInputStream in) throws IOException {
        int rva = in.readInt();
        String bytes = in.readUTF();
        return new WindowsKdSmpBootstrap.Instruction(rva, bytes);
    }

    private static void saveCache(int peOffset, int timestamp, int imageSize, boolean needSmp,
                                  Anchor[] anchors, Patch[] patches, WindowsKdSmpBootstrap.Plan smpPlan) {
        File target = resolveCacheFile();
        if (target == null) return;
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            try (var out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
                out.writeInt(CACHE_MAGIC);
                out.writeInt(CACHE_VERSION);
                out.writeInt(peOffset);
                out.writeInt(timestamp);
                out.writeInt(imageSize);
                out.writeBoolean(needSmp);
                out.writeInt(anchors.length);
                for (Anchor a : anchors) {
                    out.writeInt(a.rva());
                    out.writeInt(a.expected().length);
                    out.write(a.expected());
                }
                out.writeInt(patches.length);
                for (Patch p : patches) {
                    out.writeInt(p.rva());
                    out.writeInt(p.before().length);
                    out.write(p.before());
                    out.writeInt(p.after().length);
                    out.write(p.after());
                }
                out.writeBoolean(smpPlan != null);
                if (smpPlan != null) {
                    writeInsn(out, smpPlan.pmu());
                    writeInsn(out, smpPlan.allocatePmu());
                    writeInsn(out, smpPlan.cpuOn());
                    writeInsn(out, smpPlan.nextCpu());
                    writeInsn(out, smpPlan.startupWait());
                    writeInsn(out, smpPlan.startHandshake());
                    writeInsn(out, smpPlan.handshakeDone());
                    writeInsn(out, smpPlan.timeIpi());
                    writeInsn(out, smpPlan.timeIpiReturn());
                    writeInsn(out, smpPlan.startReturn());
                    out.writeInt(smpPlan.numberProcessors());
                    out.writeInt(smpPlan.barrierWait());
                    out.writeInt(smpPlan.psciHvcHandler());
                    out.writeInt(smpPlan.calibrateTime());
                    out.writeInt(smpPlan.ipiCheck());
                    writeInsn(out, smpPlan.ipiSetup());
                    writeInsn(out, smpPlan.gicRegistration());
                    out.writeInt(smpPlan.interruptController());
                    out.writeInt(smpPlan.gic());
                    out.writeInt(smpPlan.breakpointTable());
                    out.writeInt(smpPlan.pmuCpuReg());
                    out.writeInt(smpPlan.pmuMidrReg());
                    out.writeInt(smpPlan.pmuPmcrReg());
                    out.writeInt(smpPlan.pmuCntReg());
                }
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                if (!tmp.renameTo(target)) tmp.delete();
            } else {
                android.util.Log.i("UAVF-KD", String.format(Locale.ROOT,
                        "Saved KD kernel cache ts=0x%08x size=0x%x to %s", timestamp, imageSize, target.getName()));
            }
        } catch (IOException error) {
            android.util.Log.w("UAVF-KD", "Failed to save KD kernel cache", error);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static CachedPlan loadCache(int peOffset, int timestamp, int imageSize, boolean needSmp) {
        File target = resolveCacheFile();
        if (target == null || !target.isFile()) return null;
        try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(target)))) {
            if (in.readInt() != CACHE_MAGIC || in.readInt() != CACHE_VERSION) return null;
            if (in.readInt() != peOffset || in.readInt() != timestamp
                    || in.readInt() != imageSize || in.readBoolean() != needSmp) return null;
            int ac = in.readInt();
            if (ac < 1 || ac > 64) return null;
            Anchor[] anchors = new Anchor[ac];
            for (int i = 0; i < ac; i++) {
                int rva = in.readInt();
                int len = in.readInt();
                if (len < 1 || len > 512) return null;
                byte[] exp = new byte[len];
                in.readFully(exp);
                anchors[i] = new Anchor(rva, exp);
            }
            int pc = in.readInt();
            if (pc < 1 || pc > 64) return null;
            Patch[] patches = new Patch[pc];
            for (int i = 0; i < pc; i++) {
                int rva = in.readInt();
                int blen = in.readInt();
                if (blen < 1 || blen > 1024) return null;
                byte[] before = new byte[blen];
                in.readFully(before);
                int alen = in.readInt();
                if (alen != blen) return null;
                byte[] after = new byte[alen];
                in.readFully(after);
                patches[i] = new Patch(rva, before, after);
            }
            boolean hasSmp = in.readBoolean();
            if (hasSmp != needSmp) return null;
            WindowsKdSmpBootstrap.Plan smpPlan = null;
            if (hasSmp) {
                var pmu = readInsn(in);
                var allocatePmu = readInsn(in);
                var cpuOn = readInsn(in);
                var nextCpu = readInsn(in);
                var startupWait = readInsn(in);
                var startHandshake = readInsn(in);
                var handshakeDone = readInsn(in);
                var timeIpi = readInsn(in);
                var timeIpiReturn = readInsn(in);
                var startReturn = readInsn(in);
                int numberProcessors = in.readInt();
                int barrierWait = in.readInt();
                int psciHvcHandler = in.readInt();
                int calibrateTime = in.readInt();
                int ipiCheck = in.readInt();
                var ipiSetup = readInsn(in);
                var gicRegistration = readInsn(in);
                int interruptController = in.readInt();
                int gic = in.readInt();
                int breakpointTable = in.readInt();
                int pmuCpuReg = in.readInt();
                int pmuMidrReg = in.readInt();
                int pmuPmcrReg = in.readInt();
                int pmuCntReg = in.readInt();
                smpPlan = new WindowsKdSmpBootstrap.Plan(
                        pmu, allocatePmu, cpuOn, nextCpu, startupWait, startHandshake, handshakeDone,
                        timeIpi, timeIpiReturn, startReturn, numberProcessors, barrierWait, psciHvcHandler,
                        calibrateTime, ipiCheck, ipiSetup, gicRegistration, interruptController, gic,
                        breakpointTable, pmuCpuReg, pmuMidrReg, pmuPmcrReg, pmuCntReg);
            }
            return new CachedPlan(anchors, patches, smpPlan);
        } catch (IOException error) {
            android.util.Log.w("UAVF-KD", "Ignoring unreadable KD kernel cache", error);
            return null;
        }
    }

    private static Profile knownProfile(int offset, int timestamp, int imageSize) {
        for (Profile profile : new Profile[] {WINPE_6584, WINPE_9457}) {
            if (offset == profile.peOffset() && timestamp == profile.timestamp()
                    && imageSize == profile.imageSize()) return profile;
        }
        return null;
    }

    private static void applyPatch(StoppedMemory memory, long base, Patch patch) throws IOException {
        long address = base + patch.rva;
        for (int offset = 0; offset < patch.after.length; offset += WRITE_CHUNK_BYTES) {
            byte[] part = Arrays.copyOfRange(patch.after, offset,
                    Math.min(offset + WRITE_CHUNK_BYTES, patch.after.length));
            try {
                memory.write(address + offset, part);
            } catch (SocketTimeoutException missingReply) {
                byte[] before = Arrays.copyOfRange(patch.before, offset, offset + part.length);
                memory.recoverWrite(address + offset, before, part, missingReply);
            }
            expect(memory, address + offset, part);
        }
        expect(memory, address, patch.after);
    }

    private static void expect(StoppedMemory memory, long address, byte[] bytes) throws IOException {
        if (!Arrays.equals(memory.read(address, bytes.length), bytes)) {
            throw new IOException("Windows KD memory mismatch at 0x" + Long.toHexString(address));
        }
    }

    private static Patch patch(int rva, String before, String after) {
        return new Patch(rva, hex(before), hex(after));
    }

    private static Anchor anchor(int rva, String expected) {
        return new Anchor(rva, hex(expected));
    }

    private static Patch zeroCave(int rva, String after) {
        byte[] bytes = hex(after);
        return new Patch(rva, new byte[bytes.length], bytes);
    }

    private static byte[] hex(String value) {
        return HexFormat.of().parseHex(value);
    }
}
