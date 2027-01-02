// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves U-AVF boot and SMP adaptation sites dynamically from any ARM64
 * Windows kernel image stopped under KD, using PE exports and structural
 * ARM64 instruction signatures instead of per-build RVAs.
 */
final class WindowsKdKernelResolver {
    private static final int READ_BLOCK_BYTES = 2048;
    private static final int MAX_HEADER_BYTES = 4096;
    static final int CAVE_BYTES = 320;
    private static final int CNTV_CAVE_OFFSET = 0x00;
    private static final int CAM_CAVE_OFFSET = 0x20;
    private static final int PMCC_CAVE_OFFSET = 0x40;
    private static final int SMALL_CAVES_BYTES = 64; // CNTV (24B) + CAM (16B) aligned to 64B
    private static final int PMCC_CAVE_BYTES = 256;  // PMCC thunk (244B) aligned to 256B
    private static final int IMAGE_SCN_MEM_EXECUTE = 0x20000000;
    private static final int IMAGE_SCN_MEM_DISCARDABLE = 0x02000000;
    private static final int ARM64_BRANCH_LIMIT = 0x0700_0000; // < 128 MiB b/bl range

    record CaveLayout(int cntvCave, int camCave, int pmccCave) {}

    // Exact 244-byte EL0 PMCC trap adapter template; words at +0x48 (bl userRead32)
    // and +0xf0 (b syncHandler+4) are relocated dynamically for each kernel build.
    private static final byte[] PMCC_THUNK_TEMPLATE = HexFormat.of().parseHex(
            "7f2303d5fd7bbca9f35301a9e00702a9fd030091f30300aaf40301aa689240b9"
            + "1f0d0072c1050054689640b9087d1a53680000341f6100712105005460a640f9e1c30091020080d2"
            + "0000009480040034e83340b909691b120aa093526aa7ba723f010a6bc10300540811001249e03bd5"
            + "1f490071820000546a820291497928f80f000014c00000541f750071c20000540a4d0051897a2af8"
            + "09000014699a00f907000014a00000541f79007181000054699e00f90200001469a200f90b9e3bd5"
            + "68a640f90811009168a600f9f35341a9fd7bc4a8ff2303d5c0035fd6e00742a9f35341a9fd7bc4a8"
            + "ff2303d57f2303d500000014");

    record Section(String name, int va, int virtualSize, int rawSize, int characteristics) {
        int mappedEnd() { return va + Math.max(virtualSize, rawSize); }
        int pageAlignedEnd() { return (va + Math.max(virtualSize, rawSize) + 4095) & ~4095; }
    }

    record ResolvedKernel(
            int imageSize,
            WindowsKdBootProfile.Anchor[] anchors,
            WindowsKdBootProfile.Patch[] patches,
            WindowsKdSmpBootstrap.Plan smpPlan,
            String summary) {}

    private WindowsKdKernelResolver() {}

    static ResolvedKernel resolve(WindowsKdBootProfile.StoppedMemory memory, long base,
                                  int peOffset, int imageSize, boolean needSmp) throws IOException {
        if (imageSize < 0x100000 || imageSize > 0x10000000) {
            throw new IOException("Windows kernel image size out of range: 0x" + Integer.toHexString(imageSize));
        }
        var reader = new Reader(memory, base, imageSize);
        byte[] headerBytes = reader.read(0, MAX_HEADER_BYTES);
        var hdr = WindowsKdWire.littleEndian(headerBytes);
        int sectionCount = Short.toUnsignedInt(hdr.getShort(peOffset + 6));
        int optSize = Short.toUnsignedInt(hdr.getShort(peOffset + 20));
        int sectionTable = peOffset + 24 + optSize;
        if (sectionCount < 4 || sectionCount > 64 || optSize < 120
                || sectionTable + sectionCount * 40 > MAX_HEADER_BYTES) {
            throw new IOException("Windows kernel PE section table unavailable");
        }
        int exportRva = hdr.getInt(peOffset + 24 + 112);
        int exportSize = hdr.getInt(peOffset + 24 + 116);
        if (exportRva <= 0 || exportSize < 40 || exportRva + exportSize > imageSize) {
            throw new IOException("Windows kernel PE export directory unavailable");
        }

        Map<String, Section> sections = new HashMap<>();
        for (int i = 0; i < sectionCount; i++) {
            int off = sectionTable + i * 40;
            int end = off + 8;
            while (end > off && headerBytes[end - 1] == 0) end--;
            String name = new String(headerBytes, off, end - off, StandardCharsets.US_ASCII);
            int vsz = hdr.getInt(off + 8);
            int va = hdr.getInt(off + 12);
            int rsz = hdr.getInt(off + 16);
            int chars = hdr.getInt(off + 36);
            if (va > 0 && va < imageSize) {
                sections.put(name, new Section(name, va, vsz, rsz, chars));
            }
        }
        Section text = requireSection(sections, ".text");

        // Locate zero-fill caves in .text tail, or fall back to other executable non-discardable
        // PE section tails (contiguous 320B or split 64B + 256B) when .text tail < 320B.
        CaveLayout caves = allocateCodeCaves(sections.values(), text, reader);
        int caveBase = caves.cntvCave();
        int cntvCave = caves.cntvCave();
        int camCave = caves.camCave();
        int pmccCave = caves.pmccCave();

        var exports = new ExportTable(reader, exportRva, imageSize);
        int halGetBusData = exports.require("HalGetBusDataByOffset");
        int dbgLoadImageSymbols = exports.require("DbgLoadImageSymbols");
        int keReleaseSpinLock = exports.require("KeReleaseSpinLock");
        int keSaveStateForHibernate = exports.require("KeSaveStateForHibernate");

        // 1. PCI CAM geometry + sub-page offset + 256-byte limit.
        CamSites cam = resolveCam(reader, text, halGetBusData);
        // 2. CNTV periodic timer ACK branch.
        CntvSite cntv = resolveCntv(reader, text, keReleaseSpinLock);
        // 3. EL0 PMCC trap handler + 32-bit user-read helper.
        PmccSites pmcc = resolvePmcc(reader, text, keSaveStateForHibernate);
        // 4. DbgLoadImageSymbols quieting.
        byte[] dbgHead = reader.read(dbgLoadImageSymbols, 8);
        if (!Arrays.equals(dbgHead, HexFormat.of().parseHex("7f2303d5f30f1ff8"))) {
            throw new IOException("Unexpected DbgLoadImageSymbols prologue at 0x"
                    + Integer.toHexString(dbgLoadImageSymbols));
        }

        // Build boot patches in the established order (CAM -> CNTV -> PMCC -> DbgLoadImageSymbols).
        List<WindowsKdBootProfile.Anchor> anchors = new ArrayList<>();
        anchors.add(new WindowsKdBootProfile.Anchor(cam.accessFn, reader.read(cam.accessFn, 8)));
        anchors.add(new WindowsKdBootProfile.Anchor(pmcc.syncHandler, reader.read(pmcc.syncHandler, 8)));
        anchors.add(new WindowsKdBootProfile.Anchor(dbgLoadImageSymbols, dbgHead));
        anchors.add(new WindowsKdBootProfile.Anchor(pmcc.userRead32, reader.read(pmcc.userRead32, 8)));

        byte[] camThunk = littleEndian4(
                0x12002c10,                                       // and w16, w0, #0xfff
                0x0b100294,                                       // add w20, w20, w16
                encodeAdrp(camCave + 8, cam.mapPageRva, cam.adrpReg),
                encodeB(camCave + 12, cam.adrpRva + 4));
        byte[] cntvThunk = littleEndian6(
                0xd53be330,                                       // mrs x16, CNTV_CTL_EL0
                0x36000090,                                       // tbz w16, #0, +16
                0x927efa10,                                       // and x16, x16, #~2
                0xd51be330,                                       // msr CNTV_CTL_EL0, x16
                0xd5033fdf,                                       // isb
                encodeB(cntvCave + 20, cntv.targetRva));
        byte[] pmccThunk = PMCC_THUNK_TEMPLATE.clone();
        WindowsKdWire.littleEndian(pmccThunk)
                .putInt(0x48, encodeBl(pmccCave + 0x48, pmcc.userRead32))
                .putInt(0xf0, encodeB(pmccCave + 0xf0, pmcc.syncHandler + 4));

        List<WindowsKdBootProfile.Patch> patches = new ArrayList<>();
        patches.add(new WindowsKdBootProfile.Patch(cam.funShiftRva, new byte[]{12}, new byte[]{8}));
        patches.add(new WindowsKdBootProfile.Patch(cam.devShiftRva, new byte[]{15}, new byte[]{11}));
        patches.add(new WindowsKdBootProfile.Patch(cam.busShiftRva, new byte[]{20}, new byte[]{16}));
        patches.add(new WindowsKdBootProfile.Patch(camCave, new byte[camThunk.length], camThunk));
        patches.add(new WindowsKdBootProfile.Patch(cam.adrpRva, intBytes(cam.adrpInsn),
                intBytes(encodeB(cam.adrpRva, camCave))));
        patches.add(new WindowsKdBootProfile.Patch(cam.boundRva, intBytes(0x7140051f), intBytes(0x7104011f)));
        patches.add(new WindowsKdBootProfile.Patch(cntvCave, new byte[cntvThunk.length], cntvThunk));
        patches.add(new WindowsKdBootProfile.Patch(cntv.branchRva, intBytes(cntv.branchInsn),
                intBytes(encodeB(cntv.branchRva, cntvCave))));
        patches.add(new WindowsKdBootProfile.Patch(pmccCave, new byte[pmccThunk.length], pmccThunk));
        patches.add(new WindowsKdBootProfile.Patch(pmcc.syncHandler, intBytes(0xd503237f),
                intBytes(encodeB(pmcc.syncHandler, pmccCave))));
        patches.add(new WindowsKdBootProfile.Patch(dbgLoadImageSymbols, intBytes(0xd503237f),
                intBytes(0xd65f03c0)));

        WindowsKdSmpBootstrap.Plan smpPlan = needSmp
                ? resolveSmp(reader, exports, sections, text, cam.accessFn)
                : null;

        String summary = String.format(Locale.ROOT,
                "Dynamic ARM64 kernel resolved: cam=0x%x(shifts 0x%x/0x%x/0x%x) cntv=0x%x pmcc=0x%x(u32=0x%x) dbg=0x%x cave=0x%x reads=%d%s",
                cam.accessFn, cam.funShiftRva, cam.devShiftRva, cam.busShiftRva,
                cntv.branchRva, pmcc.syncHandler, pmcc.userRead32, dbgLoadImageSymbols, caveBase, reader.rpcCount,
                smpPlan == null ? "" : String.format(Locale.ROOT,
                        " smp(pmu=0x%x/x%d alloc=0x%x cpuOn=0x%x next=0x%x hvc=0x%x wait=0x%x hs=0x%x/0x%x ret=0x%x ipi=0x%x/0x%x gic=0x%x np=0x%x bw=0x%x bpt=0x%x)",
                        smpPlan.pmu().rva(), smpPlan.pmuCpuReg(), smpPlan.allocatePmu().rva(),
                        smpPlan.cpuOn().rva(), smpPlan.nextCpu().rva(), smpPlan.psciHvcHandler(),
                        smpPlan.startupWait().rva(), smpPlan.startHandshake().rva(),
                        smpPlan.handshakeDone().rva(), smpPlan.startReturn().rva(),
                        smpPlan.timeIpi().rva(), smpPlan.interruptController(),
                        smpPlan.gic(), smpPlan.numberProcessors(), smpPlan.barrierWait(),
                        smpPlan.breakpointTable()));
        return new ResolvedKernel(
                imageSize,
                anchors.toArray(new WindowsKdBootProfile.Anchor[0]),
                patches.toArray(new WindowsKdBootProfile.Patch[0]),
                smpPlan,
                summary);
    }

    /**
     * Allocates executable zero-padded code caves for CNTV (24B), CAM (16B), and PMCC (244B).
     * Prefers the `.text` page tail when it has >= 320 bytes; otherwise falls back to another
     * non-discardable executable section's page tail (or splits 64B + 256B across two sections).
     */
    static CaveLayout allocateCodeCaves(java.util.Collection<Section> allSections, Section text, Reader reader)
            throws IOException {
        List<Section> candidates = new ArrayList<>();
        candidates.add(text);
        List<Section> others = new ArrayList<>();
        for (Section s : allSections) {
            if (s == text || ".text".equals(s.name()) || "INIT".equals(s.name())) continue;
            if ((s.characteristics() & IMAGE_SCN_MEM_EXECUTE) == 0) continue;
            if ((s.characteristics() & IMAGE_SCN_MEM_DISCARDABLE) != 0) continue;
            if (Math.abs((long) s.va() - (long) text.va()) >= ARM64_BRANCH_LIMIT) continue;
            others.add(s);
        }
        // Prefer permanently resident non-paged executable sections first (e.g. KVASCODE, POOLCODE, PAGELK)
        others.sort((a, b) -> {
            int pa = sectionPriority(a.name());
            int pb = sectionPriority(b.name());
            return pa != pb ? Integer.compare(pa, pb) : Integer.compare(a.va(), b.va());
        });
        candidates.addAll(others);

        // Pass 1: single contiguous 320-byte cave in .text or any fallback executable section tail.
        for (Section s : candidates) {
            int start = (s.mappedEnd() + 15) & ~15;
            if (start + CAVE_BYTES <= s.pageAlignedEnd() && isZeroCave(reader, start, CAVE_BYTES)) {
                return new CaveLayout(start + CNTV_CAVE_OFFSET, start + CAM_CAVE_OFFSET, start + PMCC_CAVE_OFFSET);
            }
        }

        // Pass 2: split small caves (CNTV + CAM = 64B) and PMCC cave (256B) across two section tails.
        int smallBase = -1;
        Section smallOwner = null;
        int pmccBase = -1;
        for (Section s : candidates) {
            int start = (s.mappedEnd() + 15) & ~15;
            int avail = s.pageAlignedEnd() - start;
            if (pmccBase == -1 && avail >= PMCC_CAVE_BYTES && isZeroCave(reader, start, PMCC_CAVE_BYTES)) {
                pmccBase = start;
                if (smallBase == -1 && avail >= PMCC_CAVE_BYTES + SMALL_CAVES_BYTES
                        && isZeroCave(reader, start + PMCC_CAVE_BYTES, SMALL_CAVES_BYTES)) {
                    smallBase = start + PMCC_CAVE_BYTES;
                    smallOwner = s;
                }
                continue;
            }
            if (smallBase == -1 && avail >= SMALL_CAVES_BYTES && isZeroCave(reader, start, SMALL_CAVES_BYTES)) {
                smallBase = start;
                smallOwner = s;
            }
        }
        if (smallBase != -1 && pmccBase != -1 && smallOwner != null) {
            return new CaveLayout(smallBase + CNTV_CAVE_OFFSET, smallBase + CAM_CAVE_OFFSET, pmccBase);
        }
        throw new IOException("Insufficient zero tail in Windows kernel executable sections for runtime adapters");
    }

    private static int sectionPriority(String name) {
        if ("KVASCODE".equals(name)) return 0;
        if ("POOLCODE".equals(name)) return 1;
        if ("PAGELK".equals(name)) return 2;
        if ("PAGEKD".equals(name)) return 3;
        return 10;
    }

    private static boolean isZeroCave(Reader reader, int rva, int length) throws IOException {
        if (reader == null) return true;
        byte[] data = reader.read(rva, length);
        for (byte b : data) {
            if (b != 0) return false;
        }
        return true;
    }

    private record CamSites(int accessFn, int boundRva, int adrpRva, int adrpInsn, int adrpReg,
                            int mapPageRva, int funShiftRva, int devShiftRva, int busShiftRva) {}

    private static CamSites resolveCam(Reader reader, Section text, int halGetBusData) throws IOException {
        // HalGetBusDataByOffset calls HalpPciReadConfig via a late `bl` in the HAL PCI block.
        int anchor = halGetBusData;
        int[] busDataCode = reader.readWords(halGetBusData, 64);
        for (int i = busDataCode.length - 1; i >= 0; i--) {
            int w = busDataCode[i];
            if (isBl(w)) {
                int target = decodeBl(halGetBusData + i * 4, w);
                if (inSection(text, target) && Math.abs(target - halGetBusData) < 0x40000) {
                    anchor = target;
                    break;
                }
            }
        }
        // Search around HalpPciReadConfig first (in 8 KiB incremental steps), then wider HAL range.
        CamSites found = scanCamWindow(reader, text,
                Math.max(text.va, anchor), Math.min(text.mappedEnd(), anchor + 0x10000));
        if (found == null) {
            found = scanCamWindow(reader, text,
                    Math.max(text.va, anchor - 0x4000), anchor);
        }
        if (found == null) {
            found = scanCamWindow(reader, text,
                    Math.max(text.va, halGetBusData - 0x20000), Math.min(text.mappedEnd(), halGetBusData + 0x40000));
        }
        if (found == null) {
            throw new IOException("Could not resolve HAL PCI CAM configuration access sites");
        }
        return found;
    }

    private static CamSites scanCamWindow(Reader reader, Section text, int start, int end) throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x2040);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 0; i + 12 < words.length; i++) {
                // cmp w8, #0x1, lsl #12 (0x7140051f) preceded by mov w20, w4 (0x2a0403f4)
                if (words[i] != 0x7140051f) continue;
                boolean hasOffsetReg = false;
                for (int back = Math.max(0, i - 6); back < i; back++) {
                    if (words[back] == 0x2a0403f4) { hasOffsetReg = true; break; }
                }
                if (!hasOffsetReg) continue;
                // Look ahead for bl <calcMcfgPa>; cbz x0; adrp xR, <mapPage>
                for (int j = i + 2; j <= i + 10 && j + 2 < words.length; j++) {
                    if (!isBl(words[j])) continue;
                    int cbz = words[j + 1];
                    int adrp = words[j + 2];
                    if ((cbz & 0xff00001f) != 0xb4000000 || !isAdrp(adrp)) continue;
                    int calcPa = decodeBl(pos + j * 4, words[j]);
                    if (!inSection(text, calcPa)) continue;
                    int[] shifts = decodeMcfgShifts(reader, calcPa);
                    if (shifts != null) {
                        int boundRva = pos + i * 4;
                        int adrpRva = pos + (j + 2) * 4;
                        int fnStart = findPacibspBack(reader, boundRva, 0x40);
                        return new CamSites(fnStart != -1 ? fnStart : boundRva,
                                boundRva, adrpRva, adrp, adrp & 31, decodeAdrp(adrpRva, adrp),
                                shifts[0], shifts[1], shifts[2]);
                    }
                }
            }
        }
        return null;
    }

    private static int[] decodeMcfgShifts(Reader reader, int calcPaRva) throws IOException {
        int[] code = reader.readWords(calcPaRva, 64);
        int funRva = -1, devRva = -1, busRva = -1;
        for (int i = 0; i + 4 < code.length; i++) {
            if (!isAdrp(code[i])) continue;
            int w1 = code[i + 1];
            if ((w1 & 0xffc003ff) != 0x39400108) continue; // ldrb w8, [x8, #imm]
            int rva = decodeAdrp(calcPaRva + i * 4, code[i]) + decodeLdrbOff(w1);
            // Identify which shift by the immediately following bitfield/lsl instructions.
            if (code[i + 2] == 0xd3451c49 && (code[i + 3] == 0x9ac82129 || code[i + 4] == 0x9ac82129)) {
                funRva = rva; // ubfx x9, x2, #5, #3; ... lsl x9, x9, x8
            } else if (code[i + 2] == 0x9ac82148) {
                busRva = rva; // lsl x8, x10, x8
            } else if (code[i + 2] == 0x92401049 && code[i + 3] == 0x9ac82128) {
                devRva = rva; // and x9, x2, #0x1f; lsl x8, x9, x8
            }
        }
        if (funRva == -1 || devRva == -1 || busRva == -1) return null;
        if (Byte.toUnsignedInt(reader.read(funRva, 1)[0]) != 12
                || Byte.toUnsignedInt(reader.read(devRva, 1)[0]) != 15
                || Byte.toUnsignedInt(reader.read(busRva, 1)[0]) != 20) {
            return null;
        }
        return new int[]{funRva, devRva, busRva};
    }

    private record CntvSite(int branchRva, int branchInsn, int targetRva) {}

    private static CntvSite resolveCntv(Reader reader, Section text, int keReleaseSpinLock) throws IOException {
        CntvSite found = scanCntvWindow(reader, text,
                keReleaseSpinLock, Math.min(text.mappedEnd(), keReleaseSpinLock + 0x10000));
        if (found == null) {
            found = scanCntvWindow(reader, text,
                    Math.max(text.va, keReleaseSpinLock - 0x4000), keReleaseSpinLock);
        }
        if (found == null) {
            found = scanCntvWindow(reader, text, text.va, Math.min(text.mappedEnd(), text.va + 0x40000));
        }
        if (found == null) {
            throw new IOException("Could not resolve CNTV_CVAL_EL0 periodic timer branch");
        }
        return found;
    }

    private static CntvSite scanCntvWindow(Reader reader, Section text, int start, int end) throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x2008);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 0; i + 1 < words.length; i++) {
                // msr CNTV_CVAL_EL0, xN (0xd51be340..0xd51be35f) followed by backward `b <epilogue>`
                if ((words[i] & 0xffffffe0) != 0xd51be340) continue;
                int branch = words[i + 1];
                if (!isB(branch)) continue;
                int branchRva = pos + (i + 1) * 4;
                int target = decodeB(branchRva, branch);
                if (target < branchRva && branchRva - target <= 0x100 && inSection(text, target)) {
                    int targetWord = reader.readWord(target);
                    if ((targetWord & 0xffc07fff) == 0xa8c07bfd) { // ldp x29, x30, [sp], #imm
                        return new CntvSite(branchRva, branch, target);
                    }
                }
            }
        }
        return null;
    }

    private record PmccSites(int syncHandler, int userRead32) {}

    private static PmccSites resolvePmcc(Reader reader, Section text, int keSaveStateForHibernate) throws IOException {
        // 1. 4-byte fault-safe user read helper (ldtr w0, [x0]) right after KeSaveStateForHibernate.
        int userRead32 = scanUserRead32(reader,
                Math.max(text.va, keSaveStateForHibernate - 0x2000),
                Math.min(text.mappedEnd(), keSaveStateForHibernate + 0x4000));
        if (userRead32 == -1) {
            userRead32 = scanUserRead32(reader, Math.max(text.va, text.mappedEnd() - 0x80000), text.mappedEnd());
        }
        if (userRead32 == -1) {
            throw new IOException("Could not resolve fault-safe 32-bit user read helper");
        }

        // 2. KiArm64ExceptionVectors + 0x400 (EL0 AArch64 synchronous vector) right after KeSaveStateForHibernate.
        int syncHandler = scanExceptionVectorForSync(reader, text,
                Math.max(text.va, keSaveStateForHibernate),
                Math.min(text.mappedEnd(), keSaveStateForHibernate + 0x20000));
        if (syncHandler == -1) {
            syncHandler = scanExceptionVectorForSync(reader, text,
                    Math.max(text.va, text.mappedEnd() - 0x80000), text.mappedEnd());
        }
        if (syncHandler == -1) {
            throw new IOException("Could not resolve EL0 synchronous exception handler");
        }
        // Verify KTRAP_FRAME layout assumptions (+0x90 SPSR/ESR, +0x148 PC) inside syncHandler.
        int[] handlerCode = reader.readWords(syncHandler, 48);
        if (handlerCode[0] != 0xd503237f || handlerCode[1] != 0xa9bb53f3) {
            throw new IOException("Unexpected EL0 synchronous handler prologue at 0x"
                    + Integer.toHexString(syncHandler));
        }
        boolean sawEsr90 = false, sawPc148 = false;
        for (int w : handlerCode) {
            // ldp w*, w*, [x19, #0x90] (imm7=0x24) or ldr w*, [x19, #0x90] (imm12=0x24)
            if ((w & 0xffff83e0) == 0x29520260 || (w & 0xffffffe0) == 0xb9409260) sawEsr90 = true;
            // ldr x*, [x19, #0x148] (imm12=0x29, Rn=19)
            if ((w & 0xffffffe0) == 0xf940a660) sawPc148 = true;
        }
        if (!sawEsr90 || !sawPc148) {
            throw new IOException("EL0 synchronous handler trap frame offsets differ from expected layout");
        }
        return new PmccSites(syncHandler, userRead32);
    }

    private static int scanUserRead32(Reader reader, int start, int end) throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x1000) {
            int chunkEnd = Math.min(end, pos + 0x1020);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 0; i + 8 < words.length; i++) {
                // mov x3, #1; mov x4, #0x12ac; ... ldtr w0, [x0] (0xb8400800)
                if (words[i] == 0xd2800023 && words[i + 1] == 0xd2825584 && words[i + 6] == 0xb8400800) {
                    return pos + i * 4;
                }
            }
        }
        return -1;
    }

    private static int scanExceptionVectorForSync(Reader reader, Section text, int start, int end) throws IOException {
        // Exception vector tables are 2 KiB aligned; EL0 AArch64 sync is always at +0x400.
        int aligned = (start + 0x3ff) & ~0x3ff;
        for (int probe = aligned; probe + 24 <= end; probe += 0x400) {
            int[] words = reader.readWords(probe, 6);
            if (words[0] != 0xd10dc3ff || words[1] != 0xa9137bf2
                    || words[2] != 0xd5385212 || words[3] != 0xd35afe5e
                    || words[4] != 0xf10057df || (words[5] & 0xff00001f) != 0x54000001) {
                continue;
            }
            int stub = decodeBCond(probe + 20, words[5]);
            if (!inSection(text, stub)) continue;
            int[] stubWords = reader.readWords(stub, 32);
            for (int j = 0; j + 1 < stubWords.length; j++) {
                if (stubWords[j] == 0x910003e0 && isBl(stubWords[j + 1])) { // mov x0, sp; bl <wrapper>
                    int wrapper = decodeBl(stub + (j + 1) * 4, stubWords[j + 1]);
                    if (!inSection(text, wrapper)) continue;
                    int[] wrapWords = reader.readWords(wrapper, 16);
                    for (int k = 0; k + 1 < wrapWords.length; k++) {
                        if (wrapWords[k] == 0x910003e1 && isBl(wrapWords[k + 1])) { // mov x1, sp; bl <handler>
                            int handler = decodeBl(wrapper + (k + 1) * 4, wrapWords[k + 1]);
                            if (inSection(text, handler)) return handler;
                        }
                    }
                }
            }
        }
        return -1;
    }

    private static int nullToMinusOne() { return -1; }

    private static WindowsKdSmpBootstrap.Plan resolveSmp(
            Reader reader, ExportTable exports, Map<String, Section> sections,
            Section text, int halPciAccessFn) throws IOException {
        Section pagelk = requireSection(sections, "PAGELK");
        Section pagekd = requireSection(sections, "PAGEKD");
        Section init = requireSection(sections, "INIT");

        int halStartNextProcessor = exports.require("HalStartNextProcessor");
        int halDeferredIrq = exports.require("HalRequestDeferredRecoveryServiceInterrupt");
        int keIpiGenericCall = exports.require("KeIpiGenericCall");
        int kdReleaseDebuggerLock = exports.findOptional("KdReleaseDebuggerLock");
        int keSetProfileIrql = exports.findOptional("KeSetProfileIrql");
        int kdLogDbgPrint = exports.findOptional("KdLogDbgPrint");

        // 1. PMU & ALLOCATE_PMU
        PmuSites pmu = resolvePmu(reader, text, halPciAccessFn);

        // 2. CPU_ON, NEXT_CPU, psciHvcHandler
        PsciSites psci = resolvePsci(reader, text, halPciAccessFn);

        // 3. STARTUP_WAIT via HalStartNextProcessor -> PAGELK HalpStartProcessor -> HalpWaitForProcessorStartup
        WindowsKdSmpBootstrap.Instruction startupWait = resolveStartupWait(reader, text, pagelk, halStartNextProcessor);

        // 4. IPI check, IPI setup, interruptController
        IpiSites ipi = resolveIpi(reader, text, halDeferredIrq);

        // 5. GIC registration & gic pointer
        GicSites gic = resolveGic(reader, text, psci.cpuOnRva);

        // 6. TIME_IPI, TIME_IPI_RETURN, calibrateTime, numberProcessors (cross-check)
        TimeIpiSites timeIpi = resolveTimeIpi(reader, text, keIpiGenericCall, kdReleaseDebuggerLock, gic.regRva);

        // 7. START_HANDSHAKE, HANDSHAKE_DONE, START_RETURN, numberProcessors, barrierWait in INIT
        StartAllSites startAll = resolveStartAll(reader, init, halStartNextProcessor,
                keSetProfileIrql, timeIpi.numberProcessorsHint);

        // 8. KdpBreakpointTable in PAGEKD
        int breakpointTable = resolveBreakpointTable(reader, pagekd, kdLogDbgPrint);

        return new WindowsKdSmpBootstrap.Plan(
                instr(pmu.pmuRva, reader.read(pmu.pmuRva, 4)),
                instr(pmu.allocRva, reader.read(pmu.allocRva, 4)),
                instr(psci.cpuOnRva, reader.read(psci.cpuOnRva, 4)),
                instr(psci.nextCpuRva, reader.read(psci.nextCpuRva, 4)),
                startupWait,
                instr(startAll.handshakeRva, reader.read(startAll.handshakeRva, 4)),
                instr(startAll.handshakeDoneRva, reader.read(startAll.handshakeDoneRva, 4)),
                instr(timeIpi.callRva, reader.read(timeIpi.callRva, 4)),
                instr(timeIpi.returnRva, reader.read(timeIpi.returnRva, 4)),
                instr(startAll.startReturnRva, reader.read(startAll.startReturnRva, 4)),
                startAll.numberProcessorsRva,
                startAll.barrierWaitRva,
                psci.hvcHandlerRva,
                timeIpi.calibrateTimeRva,
                ipi.checkRva,
                instr(ipi.setupRva, reader.read(ipi.setupRva, 16)),
                instr(gic.regRva, reader.read(gic.regRva, 8)),
                ipi.controllerRva,
                gic.gicPtrRva,
                breakpointTable,
                pmu.cpuReg,
                pmu.midrReg,
                pmu.pmcrReg,
                pmu.cntReg);
    }

    private record PmuSites(int pmuRva, int allocRva, int cpuReg, int midrReg, int pmcrReg, int cntReg) {}

    private static PmuSites resolvePmu(Reader reader, Section text, int halPciAccessFn) throws IOException {
        PmuSites found = scanPmuWindow(reader, halPciAccessFn, Math.min(text.mappedEnd(), halPciAccessFn + 0x10000));
        if (found == null) {
            found = scanPmuWindow(reader, Math.max(text.va, halPciAccessFn - 0x10000), halPciAccessFn);
        }
        if (found == null) throw new IOException("Could not resolve ARM64 PMU initialization sites");
        return found;
    }

    private static PmuSites scanPmuWindow(Reader reader, int start, int end) throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x2060);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 0; i + 20 < words.length; i++) {
                // mrs x<midr>, MIDR_EL1 (0xd5380000); mrs x<pmcr>, PMCR_EL0 (0xd53b9c00); ubfx w<cnt>, w<pmcr>, #11, #5
                if ((words[i] & 0xffffffe0) != 0xd5380000) continue;
                if ((words[i + 1] & 0xffffffe0) != 0xd53b9c00) continue;
                int midrReg = words[i] & 31;
                int pmcrReg = words[i + 1] & 31;
                int ubfx = words[i + 2];
                if ((ubfx & 0xffffffe0) != (0x530b3c00 | (pmcrReg << 5))) continue;
                int cntReg = ubfx & 31;
                int movW0Cnt = 0x2a0003e0 | (cntReg << 16);
                for (int j = i + 3; j + 2 < words.length && j <= i + 20; j++) {
                    if ((words[j] & 0xff000000) == 0x35000000
                            && words[j + 1] == movW0Cnt
                            && isBl(words[j + 2])) {
                        int cpuReg = words[j] & 31;
                        return new PmuSites(pos + (i + 2) * 4, pos + (j + 2) * 4,
                                cpuReg, midrReg, pmcrReg, cntReg);
                    }
                }
            }
        }
        return null;
    }

    private record PsciSites(int cpuOnRva, int nextCpuRva, int hvcHandlerRva) {}

    private static PsciSites resolvePsci(Reader reader, Section text, int halPciAccessFn) throws IOException {
        int start = Math.max(text.va, halPciAccessFn) & ~3;
        int end = Math.min(text.mappedEnd(), halPciAccessFn + 0x20000);
        int cpuOnRva = -1, cpuOnFn = -1;
        for (int pos = start; pos < end && cpuOnRva == -1; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x20c0);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 16; i < words.length; i++) {
                if (words[i] != 0xc4000003) continue; // PSCI64 CPU_ON function ID literal
                int litRva = pos + i * 4;
                for (int j = Math.max(0, i - 40); j < i; j++) {
                    int w = words[j];
                    if ((w & 0xff00001f) == 0x18000000 && decodeLdrLit(pos + j * 4, w) == litRva) {
                        for (int k = j + 1; k < i && k <= j + 16; k++) {
                            if (words[k] == 0xd63f01e0) { // blr x15
                                cpuOnRva = pos + k * 4;
                                cpuOnFn = findPacibspBack(reader, cpuOnRva, 0x80);
                                break;
                            }
                        }
                        if (cpuOnRva != -1) break;
                    }
                }
                if (cpuOnRva != -1) break;
            }
        }
        if (cpuOnRva == -1 || cpuOnFn == -1) {
            throw new IOException("Could not resolve PSCI CPU_ON dispatch site");
        }

        // Find caller of cpuOnFn in HAL .text -> NEXT_CPU (scan backward from halPciAccessFn first!)
        int nextCpuRva = findCallerStart(reader, text, cpuOnFn,
                Math.max(text.va, halPciAccessFn - 0x4000), halPciAccessFn);
        if (nextCpuRva == -1) {
            nextCpuRva = findCallerStart(reader, text, cpuOnFn,
                    Math.max(text.va, halPciAccessFn - 0x10000),
                    Math.min(text.mappedEnd(), halPciAccessFn + 0x20000));
        }
        if (nextCpuRva == -1) {
            throw new IOException("Could not resolve PSCI NEXT_CPU caller of 0x" + Integer.toHexString(cpuOnFn));
        }

        // Right after NEXT_CPU lies the PSCI HVC wrapper calling an `hvc #0` stub.
        int hvcHandlerRva = -1;
        int[] hvcArea = reader.readWords(nextCpuRva + 0x40, 128);
        for (int i = 0; i + 20 < hvcArea.length; i++) {
            if (hvcArea[i] != 0xd503237f) continue; // pacibsp
            int candFn = nextCpuRva + 0x40 + i * 4;
            for (int j = i + 1; j < hvcArea.length && j <= i + 24; j++) {
                if (hvcArea[j] == 0xd3407c00 && j + 1 < hvcArea.length && isBl(hvcArea[j + 1])) {
                    int stub = decodeBl(nextCpuRva + 0x40 + (j + 1) * 4, hvcArea[j + 1]);
                    if (inSection(text, stub) && containsWord(reader, stub, 12, 0xd4000002)) { // hvc #0
                        hvcHandlerRva = candFn;
                        break;
                    }
                }
            }
            if (hvcHandlerRva != -1) break;
        }
        if (hvcHandlerRva == -1) {
            throw new IOException("Could not resolve PSCI HVC handler near 0x" + Integer.toHexString(nextCpuRva));
        }
        return new PsciSites(cpuOnRva, nextCpuRva, hvcHandlerRva);
    }

    private static WindowsKdSmpBootstrap.Instruction resolveStartupWait(
            Reader reader, Section text, Section pagelk, int halStartNextProcessor) throws IOException {
        int[] snp = reader.readWords(halStartNextProcessor, 32);
        int startProc = -1;
        for (int i = 0; i < snp.length; i++) {
            if (isBl(snp[i])) {
                int target = decodeBl(halStartNextProcessor + i * 4, snp[i]);
                if (inSection(pagelk, target)) { startProc = target; break; }
            }
        }
        if (startProc == -1) throw new IOException("Could not resolve HalpStartProcessor from HalStartNextProcessor");
        int[] spWords = reader.readWords(startProc, 144);
        int waitFn = -1;
        for (int i = 0; i + 4 < spWords.length; i++) {
            // add x0, x24, #0xf; bl <waitFn>; ... cmp w9, #4 (or cmp w*, #4)
            if ((spWords[i] & 0xfffffc1f) == 0x91003c00 && isBl(spWords[i + 1])) {
                int target = decodeBl(startProc + (i + 1) * 4, spWords[i + 1]);
                if (inSection(text, target)
                        && ((spWords[i + 3] & 0xfffffc1f) == 0x7100101f
                        || (spWords[i + 2] & 0xfffffc1f) == 0x7100101f)) {
                    waitFn = target;
                    break;
                }
            }
        }
        if (waitFn == -1) throw new IOException("Could not resolve HalpWaitForProcessorStartup");
        int[] wWords = reader.readWords(waitFn, 40);
        for (int i = 0; i + 1 < wWords.length; i++) {
            if (wWords[i] == 0x2a1303e0 && (wWords[i + 1] & 0xffc07fff) == 0xa8c07bfd) {
                int rva = waitFn + i * 4;
                return instr(rva, intBytes(wWords[i]));
            }
        }
        throw new IOException("Could not resolve STARTUP_WAIT mov w0, w19 in 0x" + Integer.toHexString(waitFn));
    }

    private record IpiSites(int checkRva, int setupRva, int controllerRva) {}

    private static IpiSites resolveIpi(Reader reader, Section text, int halDeferredIrq) throws IOException {
        int start = Math.max(text.va, halDeferredIrq) & ~3;
        int end = Math.min(text.mappedEnd(), halDeferredIrq + 0x2000);
        int[] words = reader.readWords(start, (end - start) / 4);
        for (int i = 0; i + 16 < words.length; i++) {
            // ldr w9, [x8, #0xf4]; tbz w9, #5, ...
            if (words[i] != 0xb940f509 || words[i + 1] != 0x362800c9) continue;
            int checkRva = start + i * 4;
            // Verify ipiSetup at checkRva + 0x38: starts with ldrh w1, [sp, #0xb2] (0x794167e1)
            int setupRva = checkRva + 0x38;
            if (words[i + 14] != 0x794167e1 || words[i + 17] != 0x9102c3e0) continue;
            // Scan backward in HalpInterruptSendIpi for `adrp xR, page; ldr x8, [xR, #off]`
            int controllerRva = -1;
            for (int j = i - 1; j >= Math.max(0, i - 64); j--) {
                if (isAdrp(words[j]) && (words[j + 1] & 0xffc0001f) == 0xf9400008
                        && ((words[j + 1] >>> 5) & 31) == (words[j] & 31)) {
                    controllerRva = decodeAdrp(start + j * 4, words[j]) + decodeLdrU64Off(words[j + 1]);
                    break;
                }
            }
            if (controllerRva != -1) {
                return new IpiSites(checkRva, setupRva, controllerRva);
            }
        }
        throw new IOException("Could not resolve HalpInterruptSendIpi sites near 0x"
                + Integer.toHexString(halDeferredIrq));
    }

    private record GicSites(int regRva, int gicPtrRva) {}

    private static GicSites resolveGic(Reader reader, Section text, int cpuOnRva) throws IOException {
        int start = Math.max(text.va, cpuOnRva) & ~3;
        int end = Math.min(text.mappedEnd(), cpuOnRva + 0x14000);
        for (int pos = start; pos < end; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x2000);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 0; i < words.length; i++) {
                if (words[i] != 0x52810568) continue; // mov w8, #0x82b
                int movRva = pos + i * 4;
                int[] tail = reader.readWords(movRva + 0x200, 0x100);
                for (int j = 0; j + 2 < tail.length; j++) {
                    // adrp x8, page; str x19, [x8, #off]; mov w0, w20 (0x2a1403e0)
                    if (isAdrp(tail[j]) && (tail[j] & 31) == 8
                            && (tail[j + 1] & 0xffc003ff) == 0xf9000113
                            && tail[j + 2] == 0x2a1403e0) {
                        int regRva = movRva + 0x200 + j * 4;
                        int gicPtr = decodeAdrp(regRva, tail[j]) + decodeStrU64Off(tail[j + 1]);
                        return new GicSites(regRva, gicPtr);
                    }
                }
            }
        }
        throw new IOException("Could not resolve GIC registration site after 0x" + Integer.toHexString(cpuOnRva));
    }

    private record TimeIpiSites(int callRva, int returnRva, int calibrateTimeRva, int numberProcessorsHint) {}

    private static TimeIpiSites resolveTimeIpi(Reader reader, Section text, int keIpiGenericCall,
                                               int kdReleaseDebuggerLock, int gicRegRva) throws IOException {
        TimeIpiSites found = null;
        if (kdReleaseDebuggerLock != -1) {
            found = scanTimeIpiWindow(reader, keIpiGenericCall,
                    kdReleaseDebuggerLock, Math.min(text.mappedEnd(), kdReleaseDebuggerLock + 0x4000));
            if (found == null) {
                found = scanTimeIpiWindow(reader, keIpiGenericCall,
                        Math.max(text.va, kdReleaseDebuggerLock - 0x4000), kdReleaseDebuggerLock);
            }
        }
        if (found == null) {
            found = scanTimeIpiWindow(reader, keIpiGenericCall,
                    Math.max(text.va, gicRegRva),
                    Math.min(text.mappedEnd(), gicRegRva + 0x60000));
        }
        if (found == null) throw new IOException("Could not resolve TIME_IPI KeIpiGenericCall site");
        return found;
    }

    private static TimeIpiSites scanTimeIpiWindow(Reader reader, int keIpiGenericCall,
                                                  int start, int end) throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x2000) {
            int chunkEnd = Math.min(end, pos + 0x2020);
            int[] words = reader.readWords(pos, (chunkEnd - pos) / 4);
            for (int i = 6; i + 1 < words.length; i++) {
                if (!isBl(words[i]) || words[i + 1] != 0x52800020) continue; // bl KeIpiGenericCall; mov w0, #1
                int callRva = pos + i * 4;
                if (decodeBl(callRva, words[i]) != keIpiGenericCall) continue;
                if (!isAdrp(words[i - 2]) || (words[i - 1] & 0xffc0001f) != 0x91000000
                        || ((words[i - 1] >>> 5) & 31) != (words[i - 2] & 31)) {
                    continue;
                }
                int calRva = decodeAdrp(pos + (i - 2) * 4, words[i - 2]) + decodeAddImm(words[i - 1]);
                int npHint = -1;
                if (isAdrp(words[i - 6]) && (words[i - 5] & 0xffc00000) == 0xb9400000
                        && ((words[i - 5] >>> 5) & 31) == (words[i - 6] & 31)) {
                    npHint = decodeAdrp(pos + (i - 6) * 4, words[i - 6]) + decodeLdrU32Off(words[i - 5]);
                }
                return new TimeIpiSites(callRva, callRva + 4, calRva, npHint);
            }
        }
        return null;
    }

    private record StartAllSites(int handshakeRva, int handshakeDoneRva, int startReturnRva,
                                 int numberProcessorsRva, int barrierWaitRva) {}

    private static StartAllSites resolveStartAll(Reader reader, Section init, int halStartNextProcessor,
                                                 int keSetProfileIrql, int npHint) throws IOException {
        int callRva = -1;
        if (keSetProfileIrql != -1 && inSection(init, keSetProfileIrql)) {
            callRva = findStartNextCall(reader, halStartNextProcessor,
                    keSetProfileIrql, Math.min(init.mappedEnd(), keSetProfileIrql + 0x2000));
        }
        if (callRva == -1) {
            callRva = findStartNextCall(reader, halStartNextProcessor, init.va, init.mappedEnd());
        }
        if (callRva == -1) {
            throw new IOException("Could not resolve KeStartAllProcessors HalStartNextProcessor call in INIT");
        }
        int handshakeRva = callRva + 4; // cmp w0, #3 (0x71000c1f)

        // HANDSHAKE_DONE: mov x0, x19 (0xaa1303e0) within +0x50 bytes
        int handshakeDoneRva = -1;
        int[] afterCall = reader.readWords(handshakeRva, 24);
        for (int i = 2; i < afterCall.length; i++) {
            if (afterCall[i] == 0xaa1303e0) {
                handshakeDoneRva = handshakeRva + i * 4;
                break;
            }
        }
        if (handshakeDoneRva == -1) {
            throw new IOException("Could not resolve HANDSHAKE_DONE mov x0, x19");
        }

        // START_RETURN and barrierWait offset: search forward for `add x8, x21, #imm; stlr wzr, [x8]; dmb sy`
        int startReturnRva = -1, barrierOffset = -1;
        int[] tail = reader.readWords(handshakeRva + 0x100, 0x140);
        for (int i = 1; i + 16 < tail.length; i++) {
            if (tail[i] == 0x889ffd1f && tail[i + 1] == 0xd5033fbf
                    && (tail[i - 1] & 0xffc003ff) == 0x910002a8) { // add x8, x21, #imm
                barrierOffset = decodeAddImm(tail[i - 1]);
                for (int j = i + 2; j + 1 < tail.length && j <= i + 24; j++) {
                    if (tail[j] == 0xd50323ff && tail[j + 1] == 0xd65f03c0) { // autibsp; ret
                        startReturnRva = handshakeRva + 0x100 + (j + 1) * 4;
                        break;
                    }
                }
                if (startReturnRva != -1) break;
            }
        }
        if (startReturnRva == -1 || barrierOffset == -1) {
            throw new IOException("Could not resolve START_RETURN and KiBarrierWait offset");
        }

        // numberProcessors: find `adrp x8, p; add x21, x8, #off` in KeStartAllProcessors prologue
        int numberProcessorsRva = -1;
        int backStart = Math.max(init.va, handshakeRva - 0x300) & ~3;
        int[] prologue = reader.readWords(backStart, (handshakeRva - backStart) / 4);
        for (int i = 0; i + 1 < prologue.length; i++) {
            if (isAdrp(prologue[i]) && (prologue[i + 1] & 0xffc0001f) == 0x91000015
                    && ((prologue[i + 1] >>> 5) & 31) == (prologue[i] & 31)) {
                int cand = decodeAdrp(backStart + i * 4, prologue[i]) + decodeAddImm(prologue[i + 1]);
                if (npHint == -1 || cand == npHint) {
                    numberProcessorsRva = cand;
                    break;
                }
            }
        }
        if (numberProcessorsRva == -1) numberProcessorsRva = npHint;
        if (numberProcessorsRva == -1) {
            throw new IOException("Could not resolve KeNumberProcessors base in KeStartAllProcessors");
        }
        return new StartAllSites(handshakeRva, handshakeDoneRva, startReturnRva,
                numberProcessorsRva, numberProcessorsRva + barrierOffset);
    }

    private static int findStartNextCall(Reader reader, int halStartNextProcessor, int start, int end)
            throws IOException {
        start &= ~3;
        for (int pos = start; pos < end; pos += 0x2000) {
            int len = Math.min(0x2008, end - pos);
            int[] words = reader.readWords(pos, len / 4);
            for (int i = 0; i + 1 < words.length; i++) {
                if (isBl(words[i]) && words[i + 1] == 0x71000c1f
                        && decodeBl(pos + i * 4, words[i]) == halStartNextProcessor) {
                    return pos + i * 4;
                }
            }
        }
        return -1;
    }

    private static int resolveBreakpointTable(Reader reader, Section pagekd, int kdLogDbgPrint) throws IOException {
        int found = -1;
        if (kdLogDbgPrint != -1 && inSection(pagekd, kdLogDbgPrint)) {
            found = scanBreakpointTable(reader, kdLogDbgPrint, Math.min(pagekd.mappedEnd(), kdLogDbgPrint + 0x3000));
        }
        if (found == -1) {
            found = scanBreakpointTable(reader, pagekd.va, pagekd.mappedEnd());
        }
        if (found == -1) throw new IOException("Could not resolve KdpBreakpointTable in PAGEKD");
        return found;
    }

    private static int scanBreakpointTable(Reader reader, int start, int end) throws IOException {
        start &= ~3;
        int[] words = reader.readWords(start, (end - start) / 4);
        for (int i = 0; i + 8 < words.length; i++) {
            // mov x11, #0x28 (or mov w*, #0x28) followed within 8 words by adrp + add + ... cmp w*, #0x20
            if ((words[i] & 0x7fffffe0) != 0x52800500) continue;
            for (int j = i + 1; j + 3 < words.length && j <= i + 6; j++) {
                if (!isAdrp(words[j])) continue;
                int add = words[j + 1];
                if ((add & 0xffc00000) != 0x91000000 || ((add >>> 5) & 31) != (words[j] & 31)) continue;
                boolean hasCmp32 = false;
                for (int k = j + 2; k < words.length && k <= j + 5; k++) {
                    if ((words[k] & 0xfffffc1f) == 0x7100801f) { hasCmp32 = true; break; }
                }
                if (hasCmp32) {
                    return decodeAdrp(start + j * 4, words[j]) + decodeAddImm(add);
                }
            }
        }
        return -1;
    }

    private static int findCallerStart(Reader reader, Section text, int calleeRva, int start, int end)
            throws IOException {
        start &= ~3;
        int[] words = reader.readWords(start, (end - start) / 4);
        for (int i = 0; i < words.length; i++) {
            if (isBl(words[i]) && decodeBl(start + i * 4, words[i]) == calleeRva) {
                int fn = findPacibspBack(reader, start + i * 4, 0x60);
                if (fn != -1 && inSection(text, fn)) return fn;
            }
        }
        return -1;
    }

    private static int findPacibspBack(Reader reader, int fromRva, int maxBackBytes) throws IOException {
        int start = Math.max(0, (fromRva - maxBackBytes) & ~3);
        int[] words = reader.readWords(start, (fromRva - start) / 4);
        for (int i = words.length - 1; i >= 0; i--) {
            if (words[i] == 0xd503237f) return start + i * 4;
        }
        return -1;
    }

    private static boolean containsWord(Reader reader, int rva, int wordCount, int target) throws IOException {
        for (int w : reader.readWords(rva, wordCount)) {
            if (w == target) return true;
        }
        return false;
    }

    private static Section requireSection(Map<String, Section> sections, String name) throws IOException {
        Section s = sections.get(name);
        if (s == null) throw new IOException("Missing required Windows kernel PE section " + name);
        return s;
    }

    private static boolean inSection(Section s, int rva) {
        return rva >= s.va && rva < s.mappedEnd();
    }

    private static WindowsKdSmpBootstrap.Instruction instr(int rva, byte[] bytes) {
        return new WindowsKdSmpBootstrap.Instruction(rva, HexFormat.of().formatHex(bytes));
    }

    private static boolean isBl(int w) { return (w & 0xfc000000) == 0x94000000; }
    private static boolean isB(int w) { return (w & 0xfc000000) == 0x14000000; }
    private static boolean isAdrp(int w) { return (w & 0x9f000000) == 0x90000000; }

    private static int decodeBl(int pcRva, int w) {
        int imm = (w & 0x03ffffff) << 6 >> 6;
        return pcRva + (imm << 2);
    }

    private static int decodeB(int pcRva, int w) {
        int imm = (w & 0x03ffffff) << 6 >> 6;
        return pcRva + (imm << 2);
    }

    private static int decodeBCond(int pcRva, int w) {
        int imm = (((w >>> 5) & 0x7ffff) << 13) >> 13;
        return pcRva + (imm << 2);
    }

    private static int decodeLdrLit(int pcRva, int w) {
        int imm = (((w >>> 5) & 0x7ffff) << 13) >> 13;
        return pcRva + (imm << 2);
    }

    private static int decodeAdrp(int pcRva, int w) {
        int imm = ((((w >>> 5) & 0x7ffff) << 2) | ((w >>> 29) & 3));
        imm = (imm << 11) >> 11;
        return (pcRva & ~0xfff) + (imm << 12);
    }

    private static int decodeAddImm(int w) { return (w >>> 10) & 0xfff; }
    private static int decodeLdrbOff(int w) { return (w >>> 10) & 0xfff; }
    private static int decodeLdrU32Off(int w) { return ((w >>> 10) & 0xfff) << 2; }
    private static int decodeLdrU64Off(int w) { return ((w >>> 10) & 0xfff) << 3; }
    private static int decodeStrU64Off(int w) { return ((w >>> 10) & 0xfff) << 3; }

    private static int encodeB(int fromRva, int toRva) throws IOException {
        int delta = toRva - fromRva;
        if ((delta & 3) != 0 || delta < -(1 << 27) || delta >= (1 << 27)) {
            throw new IOException("ARM64 branch out of range");
        }
        return 0x14000000 | ((delta >> 2) & 0x03ffffff);
    }

    private static int encodeBl(int fromRva, int toRva) throws IOException {
        int delta = toRva - fromRva;
        if ((delta & 3) != 0 || delta < -(1 << 27) || delta >= (1 << 27)) {
            throw new IOException("ARM64 call out of range");
        }
        return 0x94000000 | ((delta >> 2) & 0x03ffffff);
    }

    private static int encodeAdrp(int fromRva, int targetPageRva, int rd) throws IOException {
        long pages = ((targetPageRva & ~0xfffL) - (fromRva & ~0xfffL)) >> 12;
        if (pages < -(1L << 20) || pages >= (1L << 20)) {
            throw new IOException("ARM64 ADRP out of range");
        }
        int imm = (int) (pages & 0x1fffffL);
        return 0x90000000 | ((imm & 3) << 29) | ((imm >>> 2) << 5) | (rd & 31);
    }

    private static byte[] intBytes(int v) {
        return WindowsKdWire.littleEndian(new byte[4]).putInt(v).array();
    }

    private static byte[] littleEndian4(int a, int b, int c, int d) {
        return WindowsKdWire.littleEndian(new byte[16]).putInt(a).putInt(b).putInt(c).putInt(d).array();
    }

    private static byte[] littleEndian6(int a, int b, int c, int d, int e, int f) {
        return WindowsKdWire.littleEndian(new byte[24])
                .putInt(a).putInt(b).putInt(c).putInt(d).putInt(e).putInt(f).array();
    }

    /** Block-cached chunked virtual memory reader over a stopped KD session. */
    private static final class Reader {
        private final WindowsKdBootProfile.StoppedMemory memory;
        private final long base;
        private final int imageSize;
        private final Map<Integer, byte[]> blocks = new HashMap<>();
        int rpcCount;

        Reader(WindowsKdBootProfile.StoppedMemory memory, long base, int imageSize) {
            this.memory = memory;
            this.base = base;
            this.imageSize = imageSize;
        }

        byte[] read(int rva, int length) throws IOException {
            if (rva < 0 || length < 0 || rva + length > imageSize) {
                throw new IOException("Kernel RVA out of image bounds: 0x" + Integer.toHexString(rva));
            }
            byte[] out = new byte[length];
            int copied = 0;
            while (copied < length) {
                int pos = rva + copied;
                int blockStart = pos & ~(READ_BLOCK_BYTES - 1);
                byte[] block = block(blockStart);
                int inBlock = pos - blockStart;
                int n = Math.min(length - copied, block.length - inBlock);
                System.arraycopy(block, inBlock, out, copied, n);
                copied += n;
            }
            return out;
        }

        int readWord(int rva) throws IOException {
            return WindowsKdWire.littleEndian(read(rva, 4)).getInt(0);
        }

        int[] readWords(int rva, int count) throws IOException {
            ByteBuffer buf = WindowsKdWire.littleEndian(read(rva, count * 4));
            int[] out = new int[count];
            for (int i = 0; i < count; i++) out[i] = buf.getInt(i * 4);
            return out;
        }

        String readCString(int rva, int maxLen) throws IOException {
            byte[] raw = read(rva, Math.min(maxLen, imageSize - rva));
            int end = 0;
            while (end < raw.length && raw[end] != 0) end++;
            return new String(raw, 0, end, StandardCharsets.US_ASCII);
        }

        private byte[] block(int blockStart) throws IOException {
            byte[] cached = blocks.get(blockStart);
            if (cached != null) return cached;
            int size = Math.min(READ_BLOCK_BYTES, imageSize - blockStart);
            byte[] data = memory.read(base + Integer.toUnsignedLong(blockStart), size);
            if (data.length != size) throw new IOException("Short kernel read at 0x" + Integer.toHexString(blockStart));
            rpcCount++;
            blocks.put(blockStart, data);
            return data;
        }
    }

    /** Binary-search lookup over the PE Export Directory (.edata). */
    private static final class ExportTable {
        private final Reader reader;
        private final int numNames;
        private final int addrFuncs;
        private final int addrNames;
        private final int addrOrds;
        private final int imageSize;

        ExportTable(Reader reader, int exportRva, int imageSize) throws IOException {
            var dir = WindowsKdWire.littleEndian(reader.read(exportRva, 40));
            this.reader = reader;
            this.numNames = dir.getInt(24);
            this.addrFuncs = dir.getInt(28);
            this.addrNames = dir.getInt(32);
            this.addrOrds = dir.getInt(36);
            this.imageSize = imageSize;
            if (numNames <= 0 || numNames > 100000 || addrFuncs <= 0 || addrNames <= 0 || addrOrds <= 0) {
                throw new IOException("Invalid Windows kernel PE export directory");
            }
        }

        int require(String name) throws IOException {
            int rva = findOptional(name);
            if (rva == -1) throw new IOException("Missing required Windows kernel export " + name);
            return rva;
        }

        int findOptional(String target) throws IOException {
            int lo = 0, hi = numNames - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int nameRva = reader.readWord(addrNames + mid * 4);
                String name = reader.readCString(nameRva, 96);
                int cmp = name.compareTo(target);
                if (cmp == 0) {
                    int ord = Short.toUnsignedInt(
                            WindowsKdWire.littleEndian(reader.read(addrOrds + mid * 2, 2)).getShort(0));
                    int fnRva = reader.readWord(addrFuncs + ord * 4);
                    if (fnRva <= 0 || fnRva >= imageSize) return -1;
                    return fnRva;
                }
                if (cmp < 0) lo = mid + 1;
                else hi = mid - 1;
            }
            return -1;
        }
    }
}
