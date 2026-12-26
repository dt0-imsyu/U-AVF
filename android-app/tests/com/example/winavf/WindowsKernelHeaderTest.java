package com.example.winavf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class WindowsKernelHeaderTest {
    private static final long BASE = 0xfffff80219200000L;

    public static void main(String[] args) throws IOException {
        byte[] page = new byte[4096];
        // Header-only synthetic 26100.10248 page without PE sections must still fail closed with zero writes.
        var b = WindowsKdWire.littleEndian(page);
        b.putShort(0, (short) 0x5a4d).putInt(60, 0x118);
        b.position(0x118);
        b = b.slice().order(b.order());
        b.putInt(0, 0x4550).putShort(4, (short) 0xaa64).putInt(8, 0x36ebf1cf);
        b.putShort(20, (short) 240).putShort(24, (short) 0x20b).putInt(80, 0x124a000);
        reject(page, "section table unavailable");

        b = WindowsKdWire.littleEndian(page);
        b.putShort(0x118 + 4, (short) 0x8664);
        reject(page, "ARM64 PE");
        for (int invalid : new int[]{-1, 0, 63, 4096 - 83, Integer.MAX_VALUE}) {
            b.putInt(60, invalid);
            reject(page, "outside header page");
        }

        if (args.length == 1) {
            verifyFullKernel(Path.of(args[0]));
        }
        System.out.println("WINDOWS_KERNEL_HEADER_AND_RESOLVER_TEST=PASS");
    }

    private static void verifyFullKernel(Path kernelPath) throws IOException {
        byte[] file = Files.readAllBytes(kernelPath);
        var hdr = WindowsKdWire.littleEndian(file);
        int pe = hdr.getInt(60);
        int nsec = Short.toUnsignedInt(hdr.getShort(pe + 6));
        int opt = Short.toUnsignedInt(hdr.getShort(pe + 20));
        int imageSize = hdr.getInt(pe + 80);
        byte[] image = new byte[imageSize];
        int sizeOfHeaders = hdr.getInt(pe + 84);
        System.arraycopy(file, 0, image, 0, sizeOfHeaders);
        int secOff = pe + 24 + opt;
        for (int i = 0; i < nsec; i++, secOff += 40) {
            int rawSize = hdr.getInt(secOff + 16);
            int rawPtr = hdr.getInt(secOff + 20);
            int va = hdr.getInt(secOff + 12);
            if (rawSize > 0) System.arraycopy(file, rawPtr, image, va, rawSize);
        }

        int[] counts = new int[2]; // [reads, writes]
        var memory = new WindowsKdBootProfile.StoppedMemory() {
            @Override
            public byte[] read(long address, int size) {
                counts[0]++;
                int offset = Math.toIntExact(address - BASE);
                if (offset < 0 || offset + size > image.length) {
                    throw new AssertionError("Read out of bounds: 0x" + Integer.toHexString(offset));
                }
                return Arrays.copyOfRange(image, offset, offset + size);
            }

            @Override
            public void write(long address, byte[] data) {
                counts[1]++;
                if (data.length == 0 || data.length > 32) throw new AssertionError("Bad write chunk");
                int offset = Math.toIntExact(address - BASE);
                System.arraycopy(data, 0, image, offset, data.length);
            }
        };

        var resolved = WindowsKdBootProfile.apply(memory, BASE, BASE + 0x201000, true);
        System.out.println(resolved.summary());
        System.out.println("Total KD reads=" + counts[0] + " writes=" + counts[1]);
        if (resolved.build() != WindowsKdBootProfile.Build.DYNAMIC) {
            throw new AssertionError("Expected DYNAMIC build, got " + resolved.build());
        }
        var smp = resolved.smpPlan();
        if (smp == null) throw new AssertionError("Missing SMP plan");
        // Verify exact known 26100.10248 targets if this is 26100.10248
        if (hdr.getInt(pe + 8) == 0x36ebf1cf) {
            expectEq("funShift", image[0xc03c55], 8);
            expectEq("devShift", image[0xc03c56], 11);
            expectEq("busShift", image[0xc03c5c], 16);
            expectEq("pmu", smp.pmu().rva(), 0x4a1f04);
            expectEq("pmuCpuReg", smp.pmuCpuReg(), 21);
            expectEq("allocPmu", smp.allocatePmu().rva(), 0x4a1f38);
            expectEq("cpuOn", smp.cpuOn().rva(), 0x4ad334);
            expectEq("nextCpu", smp.nextCpu().rva(), 0x49b760);
            expectEq("hvcHandler", smp.psciHvcHandler(), 0x49b810);
            expectEq("startupWait", smp.startupWait().rva(), 0x482a4c);
            expectEq("startHandshake", smp.startHandshake().rva(), 0xb681a8);
            expectEq("handshakeDone", smp.handshakeDone().rva(), 0xb681d4);
            expectEq("startReturn", smp.startReturn().rva(), 0xb684ec);
            expectEq("timeIpi", smp.timeIpi().rva(), 0x4fc46c);
            expectEq("timeIpiReturn", smp.timeIpiReturn().rva(), 0x4fc470);
            expectEq("calibrateTime", smp.calibrateTime(), 0xac7f20);
            expectEq("ipiCheck", smp.ipiCheck(), 0x485a28);
            expectEq("interruptController", smp.interruptController(), 0xc10638);
            expectEq("gicReg", smp.gicRegistration().rva(), 0x4b25ac);
            expectEq("gic", smp.gic(), 0xdd4428);
            expectEq("numberProcessors", smp.numberProcessors(), 0xe0ba80);
            expectEq("barrierWait", smp.barrierWait(), 0xe0bc44);
            expectEq("breakpointTable", smp.breakpointTable(), 0xdbeee0);
            // Verify DbgLoadImageSymbols patched to ret (c0035fd6)
            expectEq("dbgRet", WindowsKdWire.littleEndian(image).getInt(0x2f5650), 0xd65f03c0);
        }
    }

    private static void expectEq(String label, int actual, int expected) {
        if (actual != expected) {
            throw new AssertionError(label + ": expected 0x" + Integer.toHexString(expected)
                    + " got 0x" + Integer.toHexString(actual));
        }
    }

    private static void reject(byte[] page, String message) {
        var memory = new WindowsKdBootProfile.StoppedMemory() {
            public byte[] read(long address, int size) {
                int offset = Math.toIntExact(address - BASE);
                if (offset < 0 || offset > page.length - size) throw new AssertionError("outside page");
                return Arrays.copyOfRange(page, offset, offset + size);
            }

            public void write(long address, byte[] data) {
                throw new AssertionError("unknown kernel must remain untouched");
            }
        };
        try {
            WindowsKdBootProfile.apply(memory, BASE, BASE);
            throw new AssertionError("unexpected profile match");
        } catch (IOException e) {
            if (!e.getMessage().contains(message)) throw new AssertionError(e);
        }
    }
}
