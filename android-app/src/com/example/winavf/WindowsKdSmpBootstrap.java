// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

import static com.example.winavf.WindowsKdWire.littleEndian;

/** Runtime steps for ARM64 dynamic multi-CPU boot (2..16 CPUs, pinned and dynamically resolved kernels). */
final class WindowsKdSmpBootstrap {
    record Instruction(int rva, String bytes) {}

    private enum Stop {
        PMU, ALLOCATE_PMU, CPU_ON, NEXT_CPU, STARTUP_WAIT,
        START_HANDSHAKE, HANDSHAKE_DONE, TIME_IPI, TIME_IPI_RETURN, START_RETURN
    }

    record Plan(
            Instruction pmu, Instruction allocatePmu, Instruction cpuOn, Instruction nextCpu,
            Instruction startupWait, Instruction startHandshake, Instruction handshakeDone,
            Instruction timeIpi, Instruction timeIpiReturn, Instruction startReturn,
            int numberProcessors, int barrierWait, int psciHvcHandler, int calibrateTime,
            int ipiCheck, Instruction ipiSetup, Instruction gicRegistration,
            int interruptController, int gic, int breakpointTable,
            int pmuCpuReg, int pmuMidrReg, int pmuPmcrReg, int pmuCntReg) {
        Instruction instructionFor(Stop stop) {
            return switch (stop) {
                case PMU -> pmu;
                case ALLOCATE_PMU -> allocatePmu;
                case CPU_ON -> cpuOn;
                case NEXT_CPU -> nextCpu;
                case STARTUP_WAIT -> startupWait;
                case START_HANDSHAKE -> startHandshake;
                case HANDSHAKE_DONE -> handshakeDone;
                case TIME_IPI -> timeIpi;
                case TIME_IPI_RETURN -> timeIpiReturn;
                case START_RETURN -> startReturn;
            };
        }
    }

    private static final Plan WINPE_6584_PLAN = new Plan(
            new Instruction(0x49fd3c, "133d0b53"), new Instruction(0x49fd70, "dc961794"),
            new Instruction(0x4aaf1c, "e0013fd6"), new Instruction(0x49a7c0, "7f2303d5"),
            new Instruction(0x481ebc, "e003132a"), new Instruction(0xb36084, "1f0c0071"),
            new Instruction(0xb360b0, "e00313aa"), new Instruction(0x4f895c, "59f5f597"),
            new Instruction(0x4f8960, "20008052"), new Instruction(0xb363bc, "c0035fd6"),
            0xe08a80, 0xe08c38, 0x49a870, 0xa982e0, 0x484d98,
            new Instruction(0x484dd0, "e1674179284c00b002810291e0c30291"),
            new Instruction(0x4aefbc, "28490090133505f9"),
            0xc100e0, 0xdd2a68, 0xdbc420,
            20, 10, 8, 19);

    private static final Plan WINPE_9457_PLAN = new Plan(
            new Instruction(0x49ba5c, "133d0b53"), new Instruction(0x49ba90, "90131894"),
            new Instruction(0x4a6df4, "e0013fd6"), new Instruction(0x4968e0, "7f2303d5"),
            new Instruction(0x47db0c, "e003132a"), new Instruction(0xb54140, "1f0c0071"),
            new Instruction(0xb5416c, "e00313aa"), new Instruction(0x4f3ea4, "f300f697"),
            new Instruction(0x4f3ea8, "20008052"), new Instruction(0xb54484, "c0035fd6"),
            0xe09a80, 0xe09c48, 0x496990, 0xab3b60, 0x4809e8,
            new Instruction(0x480a20, "e1674179484c00d002810291e0c30291"),
            new Instruction(0x4aaebc, "484900b013dd02f9"),
            0xc10510, 0xdd35b8, 0xdbe040,
            20, 10, 8, 19);

    static Plan planFor(WindowsKdBootProfile.Build build) {
        return switch (build) {
            case WINPE_6584 -> WINPE_6584_PLAN;
            case WINPE_9457 -> WINPE_9457_PLAN;
            case DYNAMIC -> throw new IllegalStateException("Dynamic build requires resolved SMP plan");
        };
    }

    private static final int PC = 264, SP = 256, PAGE = 4096;
    static final long GUEST_RAM_BASE = 0x80000000L;
    // Allow up to 16 GiB of guest RAM above crosvm's 2 GiB base (covers 4/6/8+ GiB VMs).
    static final long GUEST_RAM_LIMIT = GUEST_RAM_BASE + (16L << 30);
    private static final long MPIDR_AFFINITY_MASK = 0x000000FF_00FFFFFFL;
    private static final int BRK = 0xd43e0000;

    enum PmuDecision { SKIP_FALLBACK, PASS_NO_CAP, CAP_TO_20 }

    /**
     * Evaluates BSP PMCR_EL0 counter count across any ARM64 CPU (MT6899 / Cortex-A725,
     * MT6991 / Cortex-X925, Tensor, Exynos, Snapdragon) without hardcoding MIDR_EL1.
     */
    static PmuDecision evaluateBspPmu(long rawCpuReg, long pmcr) {
        int cpu = (int) rawCpuReg; // Windows HAL tests w<cpu> (lower 32 bits)
        int counters = (int) ((pmcr >>> 11) & 31);
        if (cpu != 0 || counters <= 0 || counters > 31) {
            return PmuDecision.SKIP_FALLBACK;
        }
        return counters > 20 ? PmuDecision.CAP_TO_20 : PmuDecision.PASS_NO_CAP;
    }

    static boolean isValidGuestRamAddress(long address, long alignmentMask) {
        return address >= GUEST_RAM_BASE && address < GUEST_RAM_LIMIT && (address & alignmentMask) == 0;
    }
    private static final byte[] PUBLISH = HexFormat.of().parseHex(
            "307a0bd510820091307a0bd510820091307a0bd510820091307a0bd59f3f03d5df3f03d500003ed4");
    private final WindowsKdSession kd;
    private int targetCpus;
    private final Map<Long, Probe> probes = new HashMap<>();
    private final Set<Long> startedMpidrs = new HashSet<>();
    private Plan plan;
    private long base, physical, runtime;
    private int lastCpu;
    private long pendingEntryMarkers;
    private ByteBuffer cpuOnContext;
    private boolean ipiReturned;
    private boolean online;

    private record Probe(int handle, Stop stop, byte[] original) {}

    WindowsKdSmpBootstrap(WindowsKdSession kd) {
        this(kd, Runtime.getRuntime().availableProcessors());
    }

    WindowsKdSmpBootstrap(WindowsKdSession kd, int targetCpus) {
        this.kd = kd;
        this.targetCpus = Math.max(2, Math.min(16, targetCpus));
    }

    int targetCpus() { return targetCpus; }
    private int maxCpu() { return targetCpus - 1; }
    boolean online() { return online; }

    /**
     * Synchronizes targetCpus from the EFI runtime header so OEM thermal hotplug
     * (offline host cores lowering availableProcessors()) cannot break SMP validation.
     */
    int syncTargetCpusFromEfi(long efiCpus) throws IOException {
        require(efiCpus >= 2 && efiCpus <= 32,
                "EFI runtime CPU count out of range (efiCpus=" + efiCpus + ")");
        if ((int) efiCpus != targetCpus) {
            try {
                android.util.Log.i("UAVF-Windows-Setup",
                        "Synchronizing Windows SMP targetCpus from EFI header: "
                                + targetCpus + " -> " + efiCpus);
            } catch (RuntimeException ignored) {}
            targetCpus = (int) efiCpus;
        }
        return targetCpus;
    }

    static boolean isValidMpidrAffinity(long affinity) {
        return affinity >= 0 && (affinity & ~MPIDR_AFFINITY_MASK) == 0;
    }

    void arm(long kernelBase, Plan plan) throws IOException {
        if (plan == null) throw new IOException("Missing Windows SMP bootstrap plan");
        this.base = kernelBase;
        this.plan = plan;
        probe(Stop.CPU_ON);
        probe(Stop.PMU);
    }

    boolean handle(long pc) throws IOException {
        Probe probe = probes.remove(pc);
        // The EFI callback lives on a page boundary plus 308 bytes.
        // Other boot breakpoints belong to the loader or kernel handler.
        if (probe == null && runtime == 0 && (pc & (PAGE - 1)) != 308) return false;
        if (probe == null && runtime != 0 && cpuOnContext == null) return false;
        ByteBuffer registers = kd.context();
        require(registers.getLong(PC) == pc, "stop context PC");
        if (probe == null) {
            if (runtime == 0) mapRuntime(registers, pc);
            else publishComplete(registers, pc);
            return true;
        }
        remove(pc, probe);
        switch (probe.stop()) {
            case PMU -> {
                long midr = x(registers, plan.pmuMidrReg());
                long pmcr = x(registers, plan.pmuPmcrReg());
                long rawCpu = x(registers, plan.pmuCpuReg());
                int cpu = (int) rawCpu;
                int counters = (int) ((pmcr >>> 11) & 31);
                PmuDecision decision = evaluateBspPmu(rawCpu, pmcr);
                if (decision == PmuDecision.SKIP_FALLBACK) {
                    // MT6899 / hypervisors hiding PMU counters report PMCR_EL0.N == 0
                    // (or non-BSP call). Skip the >20 counter cap safely instead of
                    // aborting Windows SMP bootstrap.
                    android.util.Log.w("UAVF-Windows-Setup",
                            "BSP PMU fallback (skipping counter cap): cpu=" + cpu
                            + " midr=0x" + Long.toHexString(midr)
                            + " pmcr=0x" + Long.toHexString(pmcr)
                            + " counters=" + counters);
                } else {
                    android.util.Log.i("UAVF-Windows-Setup", "BSP PMU midr=0x"
                            + Long.toHexString(midr) + " counters=" + counters);
                    if (decision == PmuDecision.CAP_TO_20) probe(Stop.ALLOCATE_PMU);
                }
            }
            case ALLOCATE_PMU -> {
                long requested = x(registers, 0) & 0xffffffffL;
                int cpu = (int) x(registers, plan.pmuCpuReg());
                long cnt = x(registers, plan.pmuCntReg()) & 0xffffffffL;
                if (cpu == 0 && requested > 20 && requested <= 31 && cnt == requested) {
                    kd.restoreContext(registers.putLong(8, 20));
                } else {
                    android.util.Log.w("UAVF-Windows-Setup",
                            "Skipping BSP PMU counter cap: cpu=" + cpu
                            + " requested=" + requested + " cnt=" + cnt);
                }
            }
            case CPU_ON -> redirectCpuOn(registers);
            case NEXT_CPU -> {
                require(x(registers, 0) == lastCpu + 1 && lastCpu < maxCpu(), "next CPU_ON");
                probe(Stop.CPU_ON);
            }
            case STARTUP_WAIT -> {
                require(x(registers, 19) == 4, "Windows startup wait for CPU " + lastCpu);
                long marker = readLong(runtime + lastCpu * PAGE + 48);
                require(marker == 0 || marker == 1, "invalid entry marker for CPU " + lastCpu);
                // The native startup flag can become visible before our marker.
                // Recheck a zero after the final handshake, before reporting SMP online.
                if (marker == 0) pendingEntryMarkers |= 1L << lastCpu;
                if (lastCpu == maxCpu()) probe(Stop.START_HANDSHAKE);
            }
            case START_HANDSHAKE -> {
                require(lastCpu == maxCpu() && x(registers, 0) == 4, "all secondary CPUs started");
                probe(Stop.HANDSHAKE_DONE);
            }
            case HANDSHAKE_DONE -> {
                probe(Stop.TIME_IPI);
                probe(Stop.START_RETURN);
            }
            case TIME_IPI -> configureIpi(registers);
            case TIME_IPI_RETURN -> ipiReturned = true;
            case START_RETURN -> {
                require(ipiReturned && readInt(base + plan.numberProcessors()) == targetCpus
                        && readInt(base + plan.barrierWait()) == 0, targetCpus + " Windows processors online");
                for (long pending = pendingEntryMarkers; pending != 0; pending &= pending - 1) {
                    int cpu = Long.numberOfTrailingZeros(pending);
                    require(readLong(runtime + cpu * PAGE + 48) == 1, "entry marker for CPU " + cpu);
                }
                online = true;
                android.util.Log.i("UAVF-Windows-Setup", "WINDOWS_SMP_ONLINE=" + targetCpus);
            }
        }
        return true;
    }

    private void mapRuntime(ByteBuffer registers, long pc) throws IOException {
        long candidate = x(registers, 19), mapped = x(registers, 20);
        if (!isValidGuestRamAddress(candidate, 4095L)) {
            android.util.Log.w("UAVF-Windows-Setup", "EFI callback rejected: physical=0x"
                    + Long.toUnsignedString(candidate, 16)
                    + " pc=0x" + Long.toUnsignedString(pc, 16)
                    + " virtual=0x" + Long.toUnsignedString(mapped, 16)
                    + " kernelArmed=" + (plan != null));
            require(false, "EFI runtime callback physical allocation");
        }
        require(pc == candidate + 308, "EFI runtime callback instruction");
        require(kernelAddress(mapped, PAGE), "EFI runtime callback virtual mapping");
        var header = littleEndian(kd.read(mapped, 64));
        long efiCpus = header.getLong(24);
        require(header.getLong(0) == 0x4943535046564155L && header.getLong(8) == 2
                && header.getLong(16) == candidate && efiCpus >= 2 && efiCpus <= 32
                && header.getLong(32) == PAGE && header.getLong(40) == mapped
                && header.getLong(56) == 0 && readInt(mapped + 308) == BRK,
                "EFI runtime header (efiCpus=" + efiCpus + ", targetCpus=" + targetCpus + ")");
        syncTargetCpusFromEfi(efiCpus);
        physical = candidate;
        runtime = mapped;
        kd.restoreContext(registers.putLong(PC, pc + 4));
        android.util.Log.i("UAVF-Windows-Setup", "Windows SMP EFI runtime mapping verified (cpus=" + targetCpus + ")");
    }

    private void redirectCpuOn(ByteBuffer registers) throws IOException {
        long targetMpidr = x(registers, 1);
        long entry = x(registers, 2), context = x(registers, 3);
        int cpu = lastCpu + 1;
        require(runtime != 0 && cpu <= maxCpu() && cpuOnContext == null && x(registers, 0) == 0xc4000003L
                && targetMpidr != 0 && isValidMpidrAffinity(targetMpidr) && !startedMpidrs.contains(targetMpidr)
                && x(registers, 15) == base + plan.psciHvcHandler()
                && isValidGuestRamAddress(entry, 3L)
                && isValidGuestRamAddress(context, 0xfffL),
                "CPU_ON operands");
        startedMpidrs.add(targetMpidr);
        long offset = cpu * PAGE;
        var template = littleEndian(new byte[64]);
        for (int word : new int[]{0x52800020, 0x10000170, 0xf9000200, 0xd5033f9f,
                0x58000080, 0x580000b0, 0xd61f0200, 0xd503201f}) template.putInt(word);
        template.putLong(0).putLong(physical + offset + 56).putLong(0).putInt(0xd503205f).putInt(0x17ffffff);
        require(Arrays.equals(kd.read(runtime + offset, 64), template.array())
                && Arrays.equals(kd.read(runtime + 512, PUBLISH.length), PUBLISH), "owned PSCI trampoline");
        byte[] literals = littleEndian(new byte[16]).putLong(context).putLong(entry).array();
        writeChecked(runtime + offset + 32, literals);
        registers.putLong(24, physical + offset).putLong(32, 0);
        cpuOnContext = littleEndian(registers.array().clone());
        lastCpu = cpu;
        if (cpu < maxCpu()) probe(Stop.NEXT_CPU);
        probe(Stop.STARTUP_WAIT);
        kd.restoreContext(registers.putLong(136, runtime + offset).putLong(PC, runtime + 512));
    }

    private void publishComplete(ByteBuffer registers, long pc) throws IOException {
        require(pc == runtime + 548 && x(registers, 16) == runtime + lastCpu * PAGE + 96
                && registers.getLong(SP) == cpuOnContext.getLong(SP)
                && Arrays.equals(kd.read(runtime + 512, PUBLISH.length), PUBLISH), "cache publication return");
        for (int i = 0; i < 31; i++)
            if (i != 16) require(x(registers, i) == x(cpuOnContext, i), "cache publication registers");
        kd.restoreContext(cpuOnContext);
        cpuOnContext = null;
    }

    private void configureIpi(ByteBuffer registers) throws IOException {
        require(lastCpu == maxCpu() && x(registers, 0) == base + plan.calibrateTime()
                && x(registers, 1) == registers.getLong(SP), "native time IPI");
        expect(base + plan.ipiCheck(), "09f540b9c9002836");
        expect(base + plan.ipiSetup().rva(), plan.ipiSetup().bytes());
        expect(base + plan.gicRegistration().rva(), plan.gicRegistration().bytes());
        long controller = readLong(base + plan.interruptController()), gic = readLong(base + plan.gic());
        require(kernelAddress(controller, 8) && kernelAddress(gic, 8)
                && readInt(controller + 0xf4) == 0x82b, "GIC capability");
        var metadata = littleEndian(kd.read(gic, 0x90 + targetCpus * 0x48));
        require(metadata.getInt(0x48) == targetCpus && kernelAddress(metadata.getLong(8), PAGE),
                "GIC CPU count (expected " + targetCpus + ", got " + metadata.getInt(0x48) + ")");
        long[] entryAffinities = new long[targetCpus];
        long[] entryAddresses = new long[targetCpus];
        for (int i = 0; i < targetCpus; i++) {
            int at = 0x90 + i * 0x48;
            entryAffinities[i] = metadata.getLong(at);
            entryAddresses[i] = metadata.getLong(at + 0x18);
            require(kernelAddress(metadata.getLong(at + 0x20), PAGE), "GIC redistributor mapping");
        }
        require(validateGicMappings(targetCpus, entryAffinities, entryAddresses),
                "unique GIC CPU mappings (cpus=" + targetCpus + ")");
        writeChecked(controller + 0xf4, littleEndian(new byte[4]).putInt(0x80b).array());
        probe(Stop.TIME_IPI_RETURN);
    }

    /**
     * Validates GICv3/v4 redistributor metadata for any dynamic CPU count (2..32 CPUs)
     * and clustered ARM64 MPIDR layouts (including Aff1/Aff2/Aff3 != 0).
     * Supports GICv3 (0x20000 = 128 KiB) and GICv4 (0x40000 = 256 KiB) redistributor strides.
     */
    static boolean validateGicMappings(int targetCpus, long[] entryAffinities, long[] entryAddresses) {
        if (targetCpus < 2 || targetCpus > 16) return false;
        if (entryAffinities == null || entryAddresses == null
                || entryAffinities.length != targetCpus || entryAddresses.length != targetCpus) return false;
        Set<Long> uniqueAffinities = new HashSet<>(targetCpus * 2);
        long[] sortedAddresses = new long[targetCpus];
        for (int i = 0; i < targetCpus; i++) {
            long affinity = entryAffinities[i];
            if (!isValidMpidrAffinity(affinity) || !uniqueAffinities.add(affinity)) return false;
            long address = entryAddresses[i];
            if (address < 0x01000000L || address >= GUEST_RAM_BASE || (address & 0xffffL) != 0) return false;
            sortedAddresses[i] = address;
        }
        Arrays.sort(sortedAddresses);
        long stride = sortedAddresses[1] - sortedAddresses[0];
        if (stride != 0x20000L && stride != 0x40000L) return false;
        for (int i = 1; i < targetCpus; i++) {
            if (sortedAddresses[i] - sortedAddresses[i - 1] != stride) return false;
        }
        return true;
    }

    private void probe(Stop stop) throws IOException {
        Instruction instruction = plan.instructionFor(stop);
        long address = base + instruction.rva();
        byte[] original = HexFormat.of().parseHex(instruction.bytes());
        for (long other : probes.keySet()) require(Math.abs(other - address) >= 32, "breakpoint overlap");
        require(Arrays.equals(kd.read(address, 4), original), "original instruction " + instruction.bytes());
        probes.put(address, new Probe(kd.insertBreakpoint(address), stop, original));
    }

    private void remove(long pc, Probe probe) throws IOException {
        int status = kd.removeBreakpoint(probe.handle());
        require(status == 0 || (status == 0xc0000001
                && readInt(base + plan.breakpointTable() + (probe.handle() - 1) * 40 + 32) == 0), "breakpoint removal");
        require(Arrays.equals(kd.read(pc, 4), probe.original()), "restored instruction");
    }

    private void expect(long address, String value) throws IOException {
        byte[] bytes = HexFormat.of().parseHex(value);
        require(Arrays.equals(kd.read(address, bytes.length), bytes), "kernel instruction guard");
    }

    private void writeChecked(long address, byte[] bytes) throws IOException {
        kd.write(address, bytes);
        require(Arrays.equals(kd.read(address, bytes.length), bytes), "runtime write readback");
    }

    private int readInt(long address) throws IOException { return littleEndian(kd.read(address, 4)).getInt(); }
    private long readLong(long address) throws IOException { return littleEndian(kd.read(address, 8)).getLong(); }
    private static long x(ByteBuffer context, int register) { return context.getLong(8 + register * 8); }
    private static boolean kernelAddress(long address, int alignment) {
        return address >>> 48 == 0xffff && (address & (alignment - 1)) == 0;
    }
    private static void require(boolean condition, String check) throws IOException {
        if (!condition) throw new IOException("Windows SMP validation failed: " + check);
    }
}
