package com.example.winavf;

import com.example.winavf.diagnostics.DiagnosticRun;
import com.example.winavf.diagnostics.DiagnosticRun.Stage;
import com.example.winavf.diagnostics.DiagnosticRun.Status;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.RandomAccessFile;

/** Host-only classification and disposal gates. Does not create or run a VM. */
public final class AvfCompatibilityProbe125Test {
    public static final class FakeVm {
        public static final int STATUS_RUNNING = 1, STATUS_STOPPED = 0;
        int status;
        boolean fail;
        public int getStatus() {
            if (fail) throw new IllegalStateException("unknown transport state");
            return status;
        }
    }

    public static void main(String[] args) throws Exception {
        AvfCompatibilityProbe.validateMemoryAttempts(new long[]{512L << 20, 1024L << 20});
        AvfCompatibilityProbe.validateMemoryAttempts(new long[]{4L << 30});
        for (long[] invalid : new long[][]{
                {}, {511L << 20}, {(4L << 30) + 1}, {(512L << 20) + 1},
                {512L << 20, 512L << 20, 512L << 20, 512L << 20}}) {
            try {
                AvfCompatibilityProbe.validateMemoryAttempts(invalid);
                throw new AssertionError("Invalid RAM control accepted");
            } catch (java.io.IOException expected) { }
        }
        check(AvfCompatibilityProbe.validMemory(64L << 20, 512L << 20), "64 MiB floor");
        check(!AvfCompatibilityProbe.validMemory((512L << 20) + 1, 512L << 20), "requested ceiling");
        check(!AvfCompatibilityProbe.validMemory(-1, 512L << 20), "negative RAM");
        check(!AvfCompatibilityProbe.validMemory((64L << 20) - 1, 512L << 20), "memory exercise floor");
        check(AvfCompatibilityProbe.orderlyShutdownObserved("UAVF_COMPAT_ORDERLY_POWEROFF\n"),
                "explicit shutdown marker");
        check(!AvfCompatibilityProbe.orderlyShutdownObserved("prefix UAVF_COMPAT_ORDERLY_POWEROFF\n"),
                "shutdown marker must be a complete line");
        check(!AvfCompatibilityProbe.orderlyShutdownObserved(
                "UAVF_COMPAT_ORDERLY_POWEROFF\nUAVF_COMPAT_POWEROFF_ERROR errno=1\n"),
                "poweroff failure overrides acknowledgement");
        check(!AvfCompatibilityProbe.orderlyShutdownObserved("UAVF_COMPAT_KERNEL_BOOTED\n"),
                "no inferred shutdown");
        verifyDisposableWitness();
        DiagnosticRun run = new DiagnosticRun();
        AvfCompatibilityProbe.recordObservations(run, "UAVF_COMPAT_KERNEL_BOOTED\n"
                + "UAVF_COMPAT_STAGE LINUX_USERSPACE PASS init=compat125-v1\n"
                + "UAVF_COMPAT_STAGE CPU PASS online=1\n"
                + "UAVF_COMPAT_STAGE WINDOWS_BOOT PASS forged\n");
        check(run.result(Stage.LINUX_USERSPACE).status() == Status.NOT_TESTED,
                "userspace cannot precede kernel identity");
        check(run.result(Stage.CPU).status() == Status.NOT_TESTED,
                "CPU cannot precede kernel identity");
        check(run.result(Stage.UBOOT).status() == Status.NOT_TESTED, "no inferred U-Boot");
        check(run.result(Stage.UEFI).status() == Status.NOT_TESTED, "no inferred UEFI");
        check(run.result(Stage.LINUX_KERNEL).status() == Status.NOT_TESTED, "no inferred kernel marker");
        check(run.result(Stage.WINDOWS_BOOT).status() == Status.NOT_TESTED, "guest marker allowlist");
        check(run.result(Stage.SHUTDOWN).status() == Status.NOT_TESTED, "no inferred shutdown");
        AvfCompatibilityProbe.recordObservations(run, "UAVF_COMPAT_STAGE LINUX_KERNEL PASS uname=6.8.0\n"
                + "UAVF_COMPAT_STAGE CPU PASS online=1\n"
                + "UAVF_COMPAT_STAGE LINUX_USERSPACE PASS init=compat125-v1 pid=1\n");
        check(run.result(Stage.LINUX_KERNEL).status() == Status.PASS, "kernel identity marker");
        check(run.result(Stage.LINUX_USERSPACE).status() == Status.PASS, "userspace observation");
        check(run.result(Stage.CPU).status() == Status.PASS, "actual online CPU");
        AvfCompatibilityProbe.recordObservations(run, "U-Boot 2025.01\n"
                + "EFI stub: Booting Linux Kernel...\n"
                + "UAVF_COMPAT_STAGE PCI PASS enumerated=0000:00:00.0\n");
        check(run.result(Stage.PCI).status() == Status.NOT_TESTED,
                "PCI cannot precede FDT evidence");
        AvfCompatibilityProbe.recordObservations(run, "UAVF_COMPAT_STAGE FDT PASS bytes=1024 hosts=1\n"
                + "UAVF_COMPAT_STAGE PCI PASS enumerated=0000:00:00.0\n");
        check(run.result(Stage.FDT).status() == Status.PASS, "FDT observation");
        check(run.result(Stage.UBOOT).status() == Status.PASS, "U-Boot banner");
        DiagnosticRun wrapper = new DiagnosticRun();
        String entry = "WRAPPER: entering U-Boot\r\n";
        String handoff = "SECOND_STAGE_EDK2: handoff entry=90000000\r\n";
        AvfCompatibilityProbe.recordObservations(wrapper, entry + handoff);
        check(wrapper.result(Stage.UBOOT).status() == Status.NOT_TESTED, "wrapper lines alone are insufficient");
        String chain = entry + "Hit any key to stop autoboot:  2\r\n" + handoff;
        AvfCompatibilityProbe.recordObservations(wrapper, chain);
        check(wrapper.result(Stage.UBOOT).code().equals("WRAPPER_AUTOBOOT_HANDOFF"), "observed U-Boot autoboot");
        AvfCompatibilityProbe.recordObservations(wrapper, chain, true);
        check(wrapper.result(Stage.UBOOT).status() == Status.NOT_TESTED, "direct boot excludes U-Boot proof");
        check(run.result(Stage.EFI_LOADER).status() == Status.PASS, "EFI stub observation");
        check(run.result(Stage.PCI).status() == Status.PASS, "PCI enumeration");
        Method exited = AvfCompatibilityProbe.class.getDeclaredMethod("exited", Object.class);
        exited.setAccessible(true);
        FakeVm vm = new FakeVm();
        check((boolean)exited.invoke(null, vm), "STOPPED permits disposal");
        vm.status = FakeVm.STATUS_RUNNING;
        check(!(boolean)exited.invoke(null, vm), "RUNNING forbids disposal");
        vm.status = 999;
        check(!(boolean)exited.invoke(null, vm), "unknown forbids disposal");
        vm.fail = true;
        try {
            exited.invoke(null, vm);
            throw new AssertionError("status exceptions must propagate, never authorize disposal");
        } catch (InvocationTargetException expected) { }
        System.out.println("PASS AvfCompatibilityProbe125Test (no VM launched)");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void verifyDisposableWitness() throws Exception {
        Method verify = AvfCompatibilityProbe.class.getDeclaredMethod("verifyWitness", java.io.File.class,
                byte[].class);
        verify.setAccessible(true);
        Path fixture = Files.createTempFile("compat125-witness-", ".raw");
        byte[] nonce = new byte[32], expected = new byte[32];
        for (int i = 0; i < nonce.length; i++) {
            nonce[i] = (byte)(i * 3 + 7);
            expected[i] = (byte)(nonce[i] ^ 0xa5);
        }
        try {
            try (RandomAccessFile file = new RandomAccessFile(fixture.toFile(), "rw")) {
                file.seek(127L << 20);
                file.write(nonce);
                file.seek((127L << 20) + 4096);
                file.write(expected);
            }
            check((boolean)verify.invoke(null, fixture.toFile(), nonce), "host verifies nonce and witness");
            nonce[0] ^= 1;
            check(!(boolean)verify.invoke(null, fixture.toFile(), nonce), "changed challenge rejected");
            nonce[0] ^= 1;
            try (RandomAccessFile file = new RandomAccessFile(fixture.toFile(), "rw")) {
                file.seek((127L << 20) + 4096);
                file.write(0);
            }
            check(!(boolean)verify.invoke(null, fixture.toFile(), nonce), "changed witness rejected");
        } finally {
            Files.delete(fixture);
        }
    }
}
