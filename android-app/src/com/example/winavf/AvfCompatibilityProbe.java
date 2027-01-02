package com.example.winavf;

import com.example.winavf.diagnostics.CompatibilityStatus;
import com.example.winavf.diagnostics.DiagnosticRun;
import com.example.winavf.diagnostics.DiagnosticRun.Stage;
import com.example.winavf.diagnostics.DiagnosticRun.Status;
import org.json.JSONObject;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

/** App-owned AVF proof. Attaches only its disposable boot and witness image. */
final class AvfCompatibilityProbe {
    static final String ASSET = "uavf-compat125-v1-boot.img";
    static final String MANIFEST = "uavf-compat125-v1-manifest.json";
    private static final String WRAPPER = "uavf-compat125-v1-wrapper.Image";
    private static final String VM_NAME = "uavf-avf-compatibility-125-v1";
    // Conservative fallback for the pinned U-Boot wrapper, not a platform minimum.
    // Smaller configurations belong in explicit controls until their boot is verified.
    private static final long[] MEMORY_ATTEMPTS = {4L << 30, 3L << 30, 2L << 30};
    private static final long DISK_SIZE = 128L * 1024 * 1024;
    private static final long CHALLENGE_OFFSET = 127L * 1024 * 1024;
    private static final long WITNESS_OFFSET = CHALLENGE_OFFSET + 4096;
    private static final int NONCE_BYTES = 32;
    private static final long PORT = 4069;

    record Result(CompatibilityStatus status, boolean created, boolean booted, boolean memory,
                  boolean storage, boolean vsock, long guestMemoryBytes, String details,
                  DiagnosticRun diagnostics) {
        String report() {
            return "AVF_STATUS=" + status + "\nVM_CREATED=" + created + "\nKERNEL_BOOTED=" + booted
                    + "\nMEMORY_VERIFIED=" + memory + "\nSTORAGE_VERIFIED=" + storage
                    + "\nVSOCK_VERIFIED=" + vsock + "\nGUEST_MEMORY_BYTES=" + guestMemoryBytes
                    + "\nDETAILS=" + details + "\n" + diagnostics.report();
        }
    }

    private final Context context;
    private final java.util.function.BiConsumer<Stage, DiagnosticRun.Result> progress;
    private final StringBuilder console = new StringBuilder();
    private boolean cleanupSafe = true;
    private DiagnosticRun diagnostics = new DiagnosticRun();
    private long requestedMemory;
    private AvfCapabilities.Failure apiFailure;
    AvfCapabilities.Failure apiFailure() { return apiFailure; }
    private long verifiedRequestedMemory;
    private boolean directKernel;
    private File directKernelFile, directInitrdFile;
    private Thread consoleThread;
    private volatile boolean consoleReadCancelled;
    private static final int CONSOLE_LIMIT = 64 * 1024;
    private static final java.util.regex.Pattern MEMORY_LINE = java.util.regex.Pattern.compile(
            "(?m)^UAVF_COMPAT_MEMORY flags=(\\d{1,3}) bytes=(\\d{1,12})\\r?$");
    private static final java.util.regex.Pattern PAGE_SIZE_LINE = java.util.regex.Pattern.compile(
            "(?m)^UAVF_COMPAT_PAGE_SIZE bytes=(\\d{1,6})\\r?$");
    private static final java.util.regex.Pattern DISK_PROOF_LINE = java.util.regex.Pattern.compile(
            "(?m)^UAVF_COMPAT_DISK proof=PASS offset=(\\d{1,12}) bytes=(\\d{1,4})\\r?$");
    private static final java.util.regex.Pattern PERSISTENCE_LINE = java.util.regex.Pattern.compile(
            "(?m)^UAVF_COMPAT_PERSISTENCE witness=(PASS|FAIL)\\r?$");

    /**
     * Guest stages in the order the guest emits them. A stage is only accepted after the
     * stage it depends on has been recorded, so a late or partial console cannot justify
     * an earlier conclusion.
     */
    static final java.util.List<Stage> GUEST_CHAIN = java.util.List.of(
            Stage.LINUX_KERNEL, Stage.FDT, Stage.PCI, Stage.VIRTIO_BLOCK, Stage.GPT_ESP,
            Stage.EFI_LOADER, Stage.CPU, Stage.LINUX_USERSPACE);
    static final java.util.Map<Stage, Stage> GUEST_PREREQUISITE = java.util.Map.of(
            Stage.FDT, Stage.LINUX_KERNEL,
            Stage.PCI, Stage.FDT,
            Stage.VIRTIO_BLOCK, Stage.PCI,
            Stage.GPT_ESP, Stage.VIRTIO_BLOCK,
            Stage.EFI_LOADER, Stage.GPT_ESP,
            Stage.CPU, Stage.LINUX_KERNEL,
            Stage.LINUX_USERSPACE, Stage.LINUX_KERNEL);

    AvfCompatibilityProbe(Context context) {
        this(context, (stage, result) -> {});
    }

    AvfCompatibilityProbe(Context context, java.util.function.BiConsumer<Stage, DiagnosticRun.Result> progress) {
        this.context = context.getApplicationContext();
        this.progress = progress;
    }

    Result run() {
        return run(false);
    }

    long requestedMemoryBytes() { return verifiedRequestedMemory; }

    /** Opt-in localization only. Its result never replaces the UEFI product-path result. */
    Result run(boolean enableDirectKernelLocalization) {
        verifiedRequestedMemory = 0;
        Result result = null;
        StringBuilder attempts = new StringBuilder();
        long[] memoryAttempts;
        try {
            memoryAttempts = configuredMemoryAttempts();
        } catch (Exception error) {
            diagnostics.record(Stage.VM_CREATE, Status.FAIL, "INVALID_PROBE_MANIFEST",
                    description(error));
            return new Result(CompatibilityStatus.INSUFFICIENT_DATA, false, false,
                    false, false, false, 0, description(error), diagnostics);
        }
        for (long memory : memoryAttempts) {
            diagnostics = new DiagnosticRun(java.time.Instant.now(), progress);
            synchronized (console) { console.setLength(0); }
            requestedMemory = memory;
            result = attempt();
            // Unobserved stages must name the stage that blocked them, otherwise
            // a chain that stopped at UEFI looks like an unexplained failure of
            // every later subsystem.
            diagnostics.attributeBlockedStages();
            attempts.append("memory=").append(memory).append(" cpu=ONE_CPU status=")
                    .append(result.status()).append(" details=").append(result.details()).append("; ")
                    .append(result.diagnostics().report());
            // Retry only after a failed boot and positively confirmed termination/deletion.
            // Guest-test failures are not memory failures and must not be hidden by a retry.
            if (!cleanupSafe || result.booted() || result.status() == CompatibilityStatus.INCOMPATIBLE
                    || Thread.currentThread().isInterrupted())
                break;
        }
        if (enableDirectKernelLocalization && cleanupSafe && !result.booted()
                && !Thread.currentThread().isInterrupted()
                && result.status() != CompatibilityStatus.INCOMPATIBLE) {
            AvfCompatibilityProbe localization = new AvfCompatibilityProbe(context);
            localization.directKernel = true;
            Result direct = localization.run(false);
            attempts.append("DIRECT_KERNEL_LOCALIZATION_ONLY (not UEFI evidence): ")
                    .append(direct.report());
        }
        return new Result(result.status(), result.created(), result.booted(), result.memory(),
                result.storage(), result.vsock(), result.guestMemoryBytes(), attempts.toString(), diagnostics);
    }

    /** Packaged test inputs, not a host/device-specific RAM guess. */
    private long[] configuredMemoryAttempts() throws Exception {
        try (InputStream input = com.example.winavf.components.ComponentAssetStore.open(context, MANIFEST)) {
            byte[] data = input.readNBytes(65537);
            if (data.length > 65536) throw new IOException("Probe manifest too large.");
            JSONObject manifest = new JSONObject(new String(data,
                    java.nio.charset.StandardCharsets.UTF_8));
            if (!manifest.has("memory_attempts_bytes")) return MEMORY_ATTEMPTS.clone();
            var values = manifest.getJSONArray("memory_attempts_bytes");
            if (values.length() < 1 || values.length() > 3)
                throw new IOException("Invalid probe memory attempt count.");
            long[] result = new long[values.length()];
            for (int i = 0; i < result.length; i++) result[i] = values.getLong(i);
            validateMemoryAttempts(result);
            return result;
        }
    }

    static void validateMemoryAttempts(long[] values) throws IOException {
        if (values.length < 1 || values.length > 3)
            throw new IOException("Invalid probe memory attempt count.");
        for (long value : values)
            if (value < (512L << 20) || value > (4L << 30) || (value & ((1L << 20) - 1)) != 0)
                throw new IOException("Probe RAM must be 512..4096 MiB, MiB aligned.");
    }

    private Result attempt() {
        Object manager = null;
        Object vm = null;
        File directory = null;
        InputStream serial = null;
        boolean created = false, booted = false, memory = false, storage = false, vsock = false;
        boolean creationAttempted = false;
        long bytes = 0;
        String details = "Core guest memory, disposable storage and vsock checks passed; "
                + "see per-stage evidence. Unobserved firmware, recovery and graphics phases are NOT_TESTED.";
        CompatibilityStatus status = CompatibilityStatus.INSUFFICIENT_DATA;
        try {
            Class<?> managerType = Class.forName("android.system.virtualmachine.VirtualMachineManager");
            manager = context.getSystemService(managerType);
            if (manager == null)
                throw new IOException("Android did not provide a virtualization manager.");
            int capabilities = (int)invoke(manager, "getCapabilities");
            int nonProtected = managerType.getField("CAPABILITY_NON_PROTECTED_VM").getInt(null);
            if ((capabilities & nonProtected) == 0) {
                diagnostics.record(Stage.ANDROID_AVF, Status.UNSUPPORTED, "NO_NON_PROTECTED_VM",
                        "AVF reports no non-protected VM capability.");
                return new Result(CompatibilityStatus.INCOMPATIBLE, false, false, false, false, false, 0,
                        "AVF reports no non-protected VM capability.", diagnostics);
            }
            diagnostics.record(Stage.ANDROID_AVF, Status.PASS, "CAPABILITY_PRESENT",
                    "Non-protected VM capability reported by Android.");

            Object prior = invoke(manager, "get", String.class, VM_NAME);
            if (prior != null) {
                cleanupSafe = false;
                if (!exited(prior)) {
                    throw new IOException("A compatibility VM is already running.");
                }
                invoke(manager, "delete", String.class, VM_NAME);
                cleanupSafe = true;
            }
            directory = Files.createTempDirectory(context.getCacheDir().toPath(), "avf-compat-").toFile();
            File wrapper = new File(directory, "wrapper.Image");
            File boot = new File(directory, "boot.img");
            JSONObject manifest;
            try (InputStream input = com.example.winavf.components.ComponentAssetStore.open(context, MANIFEST)) {
                byte[] data = input.readNBytes(65537);
                if (data.length > 65536)
                    throw new IOException("Probe manifest too large.");
                manifest = new JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
            }
            if (manifest.getInt("schema") != 1
                    || !manifest.getString("baseline_apk_sha256").equals(
                    "A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63")
                    || manifest.getLong("challenge_offset") != CHALLENGE_OFFSET
                    || manifest.getLong("witness_offset") != WITNESS_OFFSET)
                throw new IOException("Unsupported probe manifest.");
            copyManifestAsset(manifest, WRAPPER, wrapper);
            copyManifestAsset(manifest, ASSET, boot);
            if (directKernel) {
                directKernelFile = new File(directory, "kernel.Image");
                directInitrdFile = new File(directory, "initrd.gz");
                copyManifestAsset(manifest, "uavf-compat125-v1-kernel.Image", directKernelFile);
                copyManifestAsset(manifest, "uavf-compat125-v1-initrd.gz", directInitrdFile);
            }
            if (boot.length() != DISK_SIZE)
                throw new IOException("Unexpected probe disk geometry.");
            byte[] nonce = new byte[NONCE_BYTES];
            new SecureRandom().nextBytes(nonce);
            try (RandomAccessFile file = new RandomAccessFile(boot, "rw")) {
                file.seek(CHALLENGE_OFFSET);
                file.write(nonce);
                file.getFD().sync();
            }
            boolean useHugepages = true;
            Object config = configuration(wrapper, boot, useHugepages);
            creationAttempted = true;
            try {
                vm = AvfCapabilities.invoke(AvfCapabilities.requiredMethod(manager.getClass(),
                        "create", String.class, config.getClass()), manager, VM_NAME, config);
                created = true;
                diagnostics.record(Stage.VM_CREATE, Status.PASS, "VM_CREATED",
                        "Disposable " + (directKernel ? "direct-kernel localization" : "UEFI")
                                + " probe created; requested memory=" + requestedMemory + " cpu=ONE_CPU.");
                try {
                    serial = (InputStream)invoke(vm, "getConsoleOutput");
                    if (serial == null) throw new IOException("AVF returned no UART output stream");
                } catch (Exception uartFailure) {
                    diagnostics.record(Stage.LINUX_USERSPACE, Status.UNSUPPORTED, "UART_UNAVAILABLE",
                            description(uartFailure));
                    startGuest(vm);
                    throw uartFailure;
                }
                final InputStream reader = serial;
                consoleReadCancelled = false;
                Thread thread = new Thread(() -> readConsole(reader), "UAVF-compat-console");
                consoleThread = thread;
                thread.setDaemon(true);
                thread.start();
                startGuest(vm);
            } catch (Exception firstFailure) {
                if (!useHugepages) throw firstFailure;
                android.util.Log.w("UAVF-Compat", "Probe VM create/start failed with hugepages=true; retrying with hugepages=false", firstFailure);
                consoleReadCancelled = true;
                if (serial != null) {
                    try { serial.close(); } catch (IOException ignored) {}
                    serial = null;
                }
                if (consoleThread != null) {
                    try { consoleThread.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    consoleThread = null;
                }
                if (vm != null) {
                    try { if (!exited(vm)) invoke(vm, "stop"); awaitExited(vm, 3000); } catch (Exception ignored) {}
                    try { invoke(manager, "delete", String.class, VM_NAME); } catch (Exception ignored) {}
                    vm = null;
                }
                created = false;
                synchronized (console) { console.setLength(0); }
                useHugepages = false;
                config = configuration(wrapper, boot, false);
                vm = AvfCapabilities.invoke(AvfCapabilities.requiredMethod(manager.getClass(),
                        "create", String.class, config.getClass()), manager, VM_NAME, config);
                created = true;
                diagnostics.record(Stage.VM_CREATE, Status.PASS, "VM_CREATED",
                        "Disposable " + (directKernel ? "direct-kernel localization" : "UEFI")
                                + " probe created (hugepages=false fallback); requested memory=" + requestedMemory + " cpu=ONE_CPU.");
                try {
                    serial = (InputStream)invoke(vm, "getConsoleOutput");
                    if (serial == null) throw new IOException("AVF returned no UART output stream");
                } catch (Exception uartFailure) {
                    diagnostics.record(Stage.LINUX_USERSPACE, Status.UNSUPPORTED, "UART_UNAVAILABLE",
                            description(uartFailure));
                    startGuest(vm);
                    throw uartFailure;
                }
                final InputStream reader = serial;
                consoleReadCancelled = false;
                Thread thread = new Thread(() -> readConsole(reader), "UAVF-compat-console");
                consoleThread = thread;
                thread.setDaemon(true);
                thread.start();
                startGuest(vm);
            }
            long deadline = SystemClock.elapsedRealtime() + 95_000;
            long nextObservation = 0;
            var liveEvidence = new DiagnosticRun(java.time.Instant.now(), (stage, result) -> {
                if (stage != Stage.MEMORY && stage != Stage.STORAGE && stage != Stage.RESTART) {
                    progress.accept(stage, result);
                }
            });
            while (!observed("UAVF_COMPAT_VSOCK_READY") && !observed("UAVF_COMPAT_VSOCK_ERROR")
                    && !observed("UAVF_COMPAT_MODULE_ERROR")
                    && SystemClock.elapsedRealtime() < deadline && running(vm)) {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextObservation) {
                    recordObservations(liveEvidence, consoleTail(), directKernel);
                    nextObservation = now + 1000;
                }
                Thread.sleep(100);
            }
            booted = observed("UAVF_COMPAT_KERNEL_BOOTED");
            recordObservations();
            var memoryLine = MEMORY_LINE.matcher(consoleTail());
            if (memoryLine.find()) {
                bytes = Long.parseLong(memoryLine.group(2));
                memory = (Integer.parseInt(memoryLine.group(1)) & 1) != 0
                        && validMemory(bytes, requestedMemory);
            }
            if (!observed("UAVF_COMPAT_VSOCK_READY")) {
                diagnostics.record(booted ? Stage.VSOCK : Stage.LINUX_USERSPACE,
                        SystemClock.elapsedRealtime() >= deadline ? Status.TIMEOUT : Status.FAIL,
                        "GUEST_NOT_READY", "Guest readiness not reached within the bounded attempt.");
                throw new IOException(booted ? "The guest booted but its vsock listener was not ready."
                        : "The compatibility kernel did not reach its init marker.");
            }

            ByteBuffer response;
            try {
                response = exchange(vm, nonce, observed("UAVF_COMPAT_IO_V1"),
                    observed("UAVF_COMPAT_RENDERER_V1"), observed("UAVF_COMPAT_SOFTPIPE_V1"),
                    observed("UAVF_COMPAT_AVC_V1"));
            } catch (Exception vsockFailure) {
                diagnostics.record(Stage.VSOCK, Status.FAIL, "VSOCK_UNAVAILABLE", description(vsockFailure));
                throw vsockFailure;
            }
            if (response.getInt() != 0x31434155)
                throw new IOException("Unexpected vsock response signature.");
            int flags = response.getInt();
            bytes = response.getLong();
            byte[] reply = new byte[NONCE_BYTES];
            response.get(reply);
            if (!MessageDigest.isEqual(nonce, reply) || (flags & ~3) != 0)
                throw new IOException("The vsock challenge response did not match.");
            vsock = true;
            booted = true;
            memory = (flags & 1) != 0 && validMemory(bytes, requestedMemory);
            diagnostics.record(Stage.VSOCK, Status.PASS, "NONCE_ROUNDTRIP",
                    "Host nonce returned over AVF vsock.");
            diagnostics.record(Stage.MEMORY, memory ? Status.PASS : Status.FAIL, "PAGE_WRITE_READ",
                    "64 MiB page-pattern exercise; guest RAM=" + bytes + " requested=" + requestedMemory);
            boolean stopped = awaitExited(vm, 8000);
            if (stopped)
                consoleThread.join(1000); // Drain the final marker before classifying shutdown.
            boolean orderly = stopped && orderlyShutdownObserved(consoleTail());
            if (!orderly) {
                diagnostics.record(Stage.SHUTDOWN, Status.UNSUPPORTED, "NO_ORDERLY_EXIT",
                        "Guest did not acknowledge the optional shutdown extension and exit; host stop fallback.");
                if (!exited(vm))
                    invoke(vm, "stop");
                if (!awaitExited(vm, 5000))
                    throw new IOException("The probe VM did not stop before disk readback.");
            } else {
                diagnostics.record(Stage.SHUTDOWN, Status.PASS, "GUEST_POWEROFF_EXIT",
                        "Guest acknowledged orderly shutdown and AVF reported STOPPED.");
            }
            storage = (flags & 2) != 0 && verifyWitness(boot, nonce);
            diagnostics.record(Stage.STORAGE, storage ? Status.PASS : Status.FAIL, "DISPOSABLE_WITNESS",
                    "Guest fdatasync/readback plus host readback after confirmed VM exit.");
            if (orderly && storage) {
                consoleReadCancelled = true;
                consoleThread.join(1000);
                if (consoleThread.isAlive())
                    throw new IOException("Console reader did not exit before restart.");
                serial.close();
                synchronized (console) { console.setLength(0); }
                serial = (InputStream)invoke(vm, "getConsoleOutput");
                final InputStream restartedConsole = serial;
                consoleReadCancelled = false;
                consoleThread = new Thread(() -> readConsole(restartedConsole), "UAVF-compat-restart-console");
                consoleThread.setDaemon(true);
                consoleThread.start();
                invoke(vm, "run");
                long restartDeadline = SystemClock.elapsedRealtime() + 95_000;
                while (!observed("UAVF_COMPAT_VSOCK_READY") && running(vm)
                        && SystemClock.elapsedRealtime() < restartDeadline)
                    Thread.sleep(100);
                boolean persisted = observed("UAVF_COMPAT_PERSISTENCE witness=PASS");
                if (!observed("UAVF_COMPAT_VSOCK_READY")) {
                    diagnostics.record(Stage.RESTART, Status.TIMEOUT, "RESTART_NOT_READY",
                            "Same disposable VM did not reach readiness on second boot.");
                    throw new IOException("Disposable VM restart did not reach readiness.");
                }
                ByteBuffer second = exchange(vm, nonce, false, false, false, false);
                byte[] secondNonce = new byte[NONCE_BYTES];
                boolean signature = second.getInt() == 0x31434155;
                int secondFlags = second.getInt();
                long secondBytes = second.getLong();
                second.get(secondNonce);
                boolean restartOk = signature && secondFlags == 3
                        && validMemory(secondBytes, requestedMemory)
                        && MessageDigest.isEqual(nonce, secondNonce) && persisted;
                boolean restartStopped = awaitExited(vm, 8000);
                if (restartStopped)
                    consoleThread.join(1000);
                restartOk &= restartStopped && orderlyShutdownObserved(consoleTail());
                if (restartStopped)
                    restartOk &= verifyWitness(boot, nonce);
                diagnostics.record(Stage.RESTART, restartOk ? Status.PASS : Status.FAIL,
                        "RESTART_PERSISTENCE", "Second boot memory, nonce, pre-exchange witness=" + persisted
                                + "; orderly exit=" + restartStopped + "; host witness read only after exit.");
                if (!restartStopped)
                    throw new IOException("Restarted guest did not power off.");
                if (!restartOk)
                    throw new IOException("Disposable VM restart/persistence verification failed.");
            }
            var required = java.util.stream.Stream.of(Stage.CPU, Stage.MEMORY, Stage.STORAGE,
                    Stage.VSOCK, Stage.LINUX_KERNEL, Stage.LINUX_USERSPACE, Stage.SHUTDOWN, Stage.RESTART);
            if (!directKernel) {
                required = java.util.stream.Stream.concat(
                        java.util.stream.Stream.of(Stage.UEFI, Stage.FDT, Stage.PCI, Stage.VIRTIO_BLOCK,
                                Stage.GPT_ESP, Stage.EFI_LOADER), required);
            }
            var incomplete = required.filter(stage -> !diagnostics.passed(stage)).findFirst();
            status = incomplete.isEmpty() ? CompatibilityStatus.COMPATIBLE : CompatibilityStatus.NEEDS_WORK;
            if (incomplete.isPresent()) {
                Stage stage = incomplete.get();
                details = stage + " did not pass: " + diagnostics.result(stage).code();
            }
            // Free the 1-vCPU VM before running the real Windows-profile SMP + ACPI proof
            // so we never allocate two 4 GiB VMs at once.
            if (!directKernel && status == CompatibilityStatus.COMPATIBLE && vm != null) {
                if (!exited(vm)) invoke(vm, "stop");
                if (awaitExited(vm, 5000)) {
                    invoke(manager, "delete", String.class, VM_NAME);
                    vm = null;
                    creationAttempted = false;
                    runWindowsProfileProof(wrapper, boot, nonce);
                }
            }
        } catch (Exception error) {
            if (error instanceof InterruptedException)
                Thread.currentThread().interrupt();
            booted |= observed("UAVF_COMPAT_KERNEL_BOOTED");
            recordObservations();
            status = booted && !observed("UAVF_COMPAT_MODULE_ERROR")
                    ? CompatibilityStatus.NEEDS_WORK : CompatibilityStatus.INSUFFICIENT_DATA;
            details = description(error);
            if (error instanceof AvfCapabilities.Failure failure && apiFailure == null) apiFailure = failure;
            if (!created) {
                String code = error instanceof AvfCapabilities.Failure failure
                        ? failure.kind.name() : "CREATE_OR_CONFIGURATION_ERROR";
                diagnostics.record(Stage.VM_CREATE, Status.FAIL, code, details);
            }
        } finally {
            try {
                if (creationAttempted && vm == null)
                    throw new IOException("VM create result is unknown; disk must be retained.");
                if (vm != null) {
                    if (!exited(vm))
                        invoke(vm, "stop");
                    if (!awaitExited(vm, 5000))
                        throw new IOException("The compatibility VM is still running.");
                    invoke(manager, "delete", String.class, VM_NAME);
                }
                if (directory != null) {
                    Files.deleteIfExists(new File(directory, "boot.img").toPath());
                    Files.deleteIfExists(new File(directory, "wrapper.Image").toPath());
                    Files.deleteIfExists(new File(directory, "kernel.Image").toPath());
                    Files.deleteIfExists(new File(directory, "initrd.gz").toPath());
                    Files.delete(directory.toPath());
                }
            } catch (Exception error) {
                cleanupSafe = false;
                status = booted ? CompatibilityStatus.NEEDS_WORK : CompatibilityStatus.INSUFFICIENT_DATA;
                details += " Probe cleanup: " + description(error)
                        + ". Resources retained; no next attempt. Directory=" + directory;
            } finally {
                consoleReadCancelled = true;
                if (serial != null) {
                    try { serial.close(); } catch (IOException ignored) {}
                }
                if (consoleThread != null) {
                    try {
                        consoleThread.join(500);
                        if (consoleThread.isAlive())
                            cleanupSafe = false;
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        cleanupSafe = false;
                    }
                }
            }
        }
        if (status == CompatibilityStatus.COMPATIBLE && memory && storage && vsock && cleanupSafe)
            verifiedRequestedMemory = requestedMemory;
        return new Result(status, created, booted, memory, storage, vsock, bytes, details, diagnostics);
    }

    static boolean orderlyShutdownObserved(String output) {
        return java.util.regex.Pattern.compile("(?m)^UAVF_COMPAT_ORDERLY_POWEROFF\\r?$").matcher(output).find()
                && !output.contains("UAVF_COMPAT_POWEROFF_ERROR");
    }

    public static boolean validMemory(long bytes, long requested) {
        return bytes >= 64L * 1024 * 1024 && bytes <= requested;
    }

    private Object configuration(File wrapper, File boot, boolean useHugepages) throws Exception {
        Class<?> image = AvfConfigAdapter.imageType();
        Object custom = AvfConfigAdapter.imageBuilder(image, VM_NAME, VM_NAME, directKernel ? directKernelFile : wrapper);
        if (directKernel) {
            invoke(custom, "setInitrdPath", String.class, directInitrdFile.getAbsolutePath());
            invoke(custom, "setParams", String.class, "console=ttyS0 earlycon=uart8250,mmio,0x3f8 rdinit=/init");
        }
        AvfCapabilities.optional(custom, "useAutoMemoryBalloon", boolean.class, false);
        Class<?> disk = Class.forName(image.getName() + "$Disk");
        AvfConfigAdapter.addDisk(custom, disk, boot, false);

        Object builder = AvfConfigAdapter.vmBuilder(context, requestedMemory, "CPU_TOPOLOGY_ONE_CPU", useHugepages);
        AvfCapabilities.optional(builder, "setDebugLevel", int.class, 1);
        AvfCapabilities.optional(builder, "setVmOutputCaptured", boolean.class, true);
        AvfConfigAdapter.configureUart(builder);
        invoke(builder, "setCustomImageConfig", image, invoke(custom, "build"));
        return invoke(builder, "build");
    }

    private void copyAsset(String name, File file, long size, String hash) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = com.example.winavf.components.ComponentAssetStore.open(context, name); FileOutputStream output = new FileOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            long count = 0;
            for (int read; (read = input.read(buffer)) != -1;) {
                count += read;
                if (count > size)
                    throw new IOException("Unexpected size for " + name);
                digest.update(buffer, 0, read);
                output.write(buffer, 0, read);
            }
            if (count != size || !HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(hash))
                throw new IOException("Asset verification failed for " + name);
        }
    }

    private void copyManifestAsset(JSONObject manifest, String name, File target) throws Exception {
        JSONObject entry = manifest.getJSONObject("assets").getJSONObject(name);
        long size = entry.getLong("bytes");
        String hash = entry.getString("sha256");
        if (size <= 0 || size > DISK_SIZE || !hash.matches("[A-Fa-f0-9]{64}"))
            throw new IOException("Invalid probe asset entry: " + name);
        copyAsset(name, target, size, hash);
    }

    private void recordObservations() {
        recordObservations(diagnostics, consoleTail(), directKernel);
    }

    /** Code→status for explicit guest failures. An unknown code is FAIL, never PASS. */
    static Status failureStatus(String code) {
        switch (code) {
            case "PCI_MMIO_WINDOW_ABSENT":
            case "PCI_DEVICE_ABSENT":
            case "PCI_VIRTIO_ABSENT":
            case "VIRTIO_BLOCK_ABSENT":
            case "GPT_DISK_UNAVAILABLE":
            case "FDT_NOT_EXPORTED":
            case "MEMORY_INSUFFICIENT":
                return Status.UNSUPPORTED;
            case "FDT_MALFORMED":
            case "FDT_PCI_REG_INVALID":
            case "GPT_HEADER_INVALID":
            case "GPT_HEADER_CRC_MISMATCH":
            case "GPT_ENTRY_CRC_MISMATCH":
            case "GPT_GEOMETRY_INVALID":
            case "GPT_SIGNATURE_ABSENT":
            case "ESP_PARTITION_OUT_OF_DISK":
            case "MEMORY_PAGE_SIZE_INVALID":
            case "MEMORY_ALIGNMENT_INVALID":
            case "VSOCK_NONCE_MISMATCH":
                return Status.FAIL;
            default:
                // Unreadable/absent I/O, size mismatches and unknown codes.
                return Status.FAIL;
        }
    }

    static Stage guestStage(String name) {
        for (Stage stage : GUEST_CHAIN) {
            if (stage.name().equals(name))
                return stage;
        }
        return null;
    }

    /**
     * Accept only ordered, prerequisite-satisfied guest observations plus explicit failures.
     * A guest cannot certify Windows, Mavk, VirGL or software-desktop stages, and Linux
     * boot never fills them.
     */
    public static void recordObservations(DiagnosticRun diagnostics, String output) {
        recordObservations(diagnostics, output, false);
    }

    public static void recordObservations(DiagnosticRun diagnostics, String output,
                                          boolean directKernelLocalization) {
        var marker = java.util.regex.Pattern.compile(
                "(?m)^UAVF_COMPAT_STAGE ([A-Z_]{1,40}) PASS ([^\\r\\n]{0,240})\\r?$").matcher(output);
        while (marker.find()) {
            Stage stage = guestStage(marker.group(1));
            if (stage == null)
                continue;
            Stage prerequisite = GUEST_PREREQUISITE.get(stage);
            if (prerequisite != null && diagnostics.result(prerequisite).status() != Status.PASS)
                continue;
            if (diagnostics.result(stage).status() == Status.PASS)
                continue;
            diagnostics.record(stage, Status.PASS, "GUEST_OBSERVATION", marker.group(2));
        }
        var failure = java.util.regex.Pattern.compile(
                "(?m)^UAVF_COMPAT_FAIL stage=([A-Z_]{1,40}) code=([A-Z0-9_]{1,64}) detail=([^\\r\\n]{0,240})\\r?$")
                .matcher(output);
        while (failure.find()) {
            Stage stage = guestStage(failure.group(1));
            if (stage == null)
                continue;
            Status status = failureStatus(failure.group(2));
            if (diagnostics.result(stage).status() == Status.PASS)
                continue;
            diagnostics.record(stage, status, failure.group(2), failure.group(3));
        }
        if (!directKernelLocalization) {
            if (java.util.regex.Pattern.compile("(?m)^U-Boot \\d{4}\\.\\d").matcher(output).find())
                diagnostics.record(Stage.UBOOT, Status.PASS, "SERIAL_BANNER",
                        "U-Boot version banner observed.");
            else if (observedWrapperAutoboot(output))
                diagnostics.record(Stage.UBOOT, Status.PASS, "WRAPPER_AUTOBOOT_HANDOFF",
                        "Serial recorded U-Boot's autoboot prompt and its second-stage EDK2 handoff.");
            if (output.contains("UEFI firmware (version "))
                diagnostics.record(Stage.UEFI, Status.PASS, "FIRMWARE_BANNER",
                        "Kernel reported UEFI firmware.");
        } else {
            diagnostics.record(Stage.UBOOT, Status.NOT_TESTED, "DIRECT_KERNEL_LOCALIZATION",
                    "Direct kernel boot bypasses firmware; no UEFI evidence.");
            diagnostics.record(Stage.UEFI, Status.NOT_TESTED, "DIRECT_KERNEL_LOCALIZATION",
                    "Direct kernel boot bypasses firmware; no UEFI evidence.");
        }
        if (output.contains("EFI stub: Booting Linux Kernel"))
            diagnostics.record(Stage.EFI_LOADER, Status.PASS, "EFI_STUB_BANNER",
                    "Linux EFI stub executed.");
        var page = PAGE_SIZE_LINE.matcher(output);
        if (page.find()) {
            long size = Long.parseLong(page.group(1));
            boolean valid = size >= 4096 && size <= 65536 && (size & (size - 1)) == 0;
            diagnostics.record(Stage.MEMORY, valid ? diagnostics.result(Stage.MEMORY).status() : Status.FAIL,
                    "GUEST_PAGE_SIZE", "Guest page size=" + size + " valid=" + valid);
        }
        var disk = DISK_PROOF_LINE.matcher(output);
        if (disk.find())
            diagnostics.record(Stage.STORAGE, Status.PASS, "GUEST_WRITE_READBACK",
                    "offset=" + disk.group(1) + " bytes=" + disk.group(2) + "; host readback after exit.");
        var persisted = PERSISTENCE_LINE.matcher(output);
        if (persisted.find() && "PASS".equals(persisted.group(1)))
            diagnostics.record(Stage.RESTART, Status.PASS, "PRE_EXCHANGE_WITNESS",
                    "Witness from the previous boot observed before this boot wrote it.");
        var cpus = java.util.regex.Pattern.compile("(?m)^UAVF_COMPAT_CPU online=(\\d{1,6})\\r?$").matcher(output);
        if (cpus.find())
            diagnostics.record(Stage.CPU, Long.parseLong(cpus.group(1)) == 1 ? Status.PASS : Status.FAIL,
                    "ONE_CPU_ONLINE", "Guest online CPUs=" + cpus.group(1) + "; match-host phase NOT_TESTED.");
    }

    private static boolean observedWrapperAutoboot(String output) {
        int entry = output.indexOf("WRAPPER: entering U-Boot");
        int autoboot = output.indexOf("Hit any key to stop autoboot:", entry);
        int handoff = output.indexOf("SECOND_STAGE_EDK2: handoff entry=", autoboot);
        return entry >= 0 && autoboot > entry && handoff > autoboot;
    }

    private ByteBuffer exchange(Object vm, byte[] nonce, boolean media, boolean renderer, boolean softpipe, boolean avc)
            throws Exception {
        try (ParcelFileDescriptor socket = (ParcelFileDescriptor)invoke(vm, "connectVsock", long.class, PORT)) {
            var fd = socket.getFileDescriptor();
            long deadline = SystemClock.elapsedRealtime() + 5000;
            waitForSocket(fd, OsConstants.POLLOUT, deadline);
            FileOutputStream output = new FileOutputStream(fd);
            output.write(nonce);
            FileInputStream input = new FileInputStream(fd);
            byte[] reply = readProof(fd, input, 48, deadline);
            byte[] audio = null;
            byte[] video = null;
            if (ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).getInt() == 0x31434155
                    && MessageDigest.isEqual(nonce, Arrays.copyOfRange(reply, 16, 48))) {
                if (renderer) receiveRendererProof(fd, input, output, Stage.LLVMPIPE);
                if (softpipe) receiveRendererProof(fd, input, output, Stage.SOFTPIPE);
                if (media) audio = receiveMediaProof(fd, input, output);
                if (avc) video = receiveAvcProof(fd, input, output);
            }
            requestProbePoweroff(fd, output);
            if (audio != null) verifyAudio(audio);
            if (video != null) verifyAvc(video);
            verifyHostMavk();
            return ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    private void verifyHostMavk() {
        String raw = GpuAccelerationProbe.runRaw();
        var report = com.example.winavf.diagnostics.GpuProbeReport.parse(raw);
        if ("ready".equals(report.verdict())) {
            diagnostics.record(Stage.MAVK, Status.PASS, "GPU_4STAGE_MALI_READY", raw);
        } else if ("experimental".equals(report.verdict())) {
            diagnostics.record(Stage.MAVK, Status.PASS, "GPU_4STAGE_EXPERIMENTAL", raw);
        } else if ("limited".equals(report.verdict())) {
            diagnostics.record(Stage.MAVK, Status.UNSUPPORTED, "GPU_4STAGE_LIMITED", raw);
        } else {
            diagnostics.record(Stage.MAVK, Status.UNSUPPORTED, "GPU_4STAGE_UNSUPPORTED", raw);
        }
    }

    /**
     * Real Windows-profile VM boot proof using the exact WindowsAvfOwner Binder path:
     * CPU_TOPOLOGY_MATCH_HOST (SMP vCPU > 1) + EDK2 UEFI + ACPI table checksum audit
     * (RSDP/XSDT/FADT/MADT/GTDT/PPTT/MCFG) + 4 GiB RAM + virtio-blk disk + vsock.
     */
    private void runWindowsProfileProof(File wrapper, File boot, byte[] nonce) {
        int hostCpus = Math.max(1, Runtime.getRuntime().availableProcessors());
        var winApi = AvfCapabilities.windowsPreflight(context);
        var startApi = AvfCapabilities.transportPreflight(AvfCapabilities.class.getClassLoader(), true, "START");
        var vsockApi = AvfCapabilities.transportPreflight(AvfCapabilities.class.getClassLoader(), true, "VSOCK");
        if (!winApi.available() || !startApi.available() || !vsockApi.available()) {
            String reason = !winApi.available() ? winApi.failures.get(0).getMessage()
                    : !startApi.available() ? startApi.failures.get(0).getMessage()
                    : vsockApi.failures.get(0).getMessage();
            diagnostics.record(Stage.WINDOWS_BOOT, Status.UNSUPPORTED, "WINDOWS_AVF_API_UNAVAILABLE", reason);
            return;
        }
        StringBuilder winConsole = new StringBuilder();
        ParcelFileDescriptor[] outPipe = null;
        ParcelFileDescriptor[] inPipe = null;
        ParcelFileDescriptor[] logPipe = null;
        Thread readerThread = null;
        WindowsAvfOwner owner = null;
        Object winVm = null;
        boolean binderOk = false;
        boolean vsockOk = false;
        String explicitError = "";
        final boolean[] stopReader = {false};
        try {
            boolean matchHost = hostCpus > 1;
            boolean useHugepages = true;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    Object raw = WindowsAvfOwner.rawConfig(context, wrapper, boot, requestedMemory, matchHost, false, null, useHugepages);
                    owner = new WindowsAvfOwner(raw);
                    outPipe = ParcelFileDescriptor.createPipe();
                    inPipe = ParcelFileDescriptor.createPipe();
                    logPipe = ParcelFileDescriptor.createPipe();
                    winVm = owner.create(outPipe[1], inPipe[0], logPipe[1]);
                    // Close VM-side ends in host so EOF propagates on VM exit
                    closeQuietly(outPipe[1]); outPipe[1] = null;
                    closeQuietly(inPipe[0]); inPipe[0] = null;
                    closeQuietly(logPipe[1]); logPipe[1] = null;
                    closeQuietly(logPipe[0]); logPipe[0] = null;
                    owner.start(winVm);
                    binderOk = true;
                    break;
                } catch (Throwable startFailure) {
                    if (!useHugepages || attempt > 0) throw startFailure;
                    android.util.Log.w("UAVF-Compat", "Windows profile probe failed with hugepages=true; retrying with hugepages=false", startFailure);
                    if (owner != null) {
                        if (winVm != null) {
                            try { owner.stop(winVm); } catch (Throwable ignored) {}
                            winVm = null;
                        }
                        owner.close();
                        owner = null;
                    }
                    if (outPipe != null) { closeQuietly(outPipe[0]); closeQuietly(outPipe[1]); outPipe = null; }
                    if (inPipe != null) { closeQuietly(inPipe[0]); closeQuietly(inPipe[1]); inPipe = null; }
                    if (logPipe != null) { closeQuietly(logPipe[0]); closeQuietly(logPipe[1]); logPipe = null; }
                    useHugepages = false;
                }
            }

            final FileInputStream serialIn = new FileInputStream(outPipe[0].getFileDescriptor());
            readerThread = new Thread(() -> {
                byte[] buf = new byte[2048];
                try {
                    while (!stopReader[0]) {
                        StructPollfd pfd = new StructPollfd();
                        pfd.fd = serialIn.getFD();
                        pfd.events = (short) OsConstants.POLLIN;
                        if (Os.poll(new StructPollfd[]{pfd}, 100) == 0) continue;
                        if (stopReader[0]) break;
                        if ((pfd.revents & (OsConstants.POLLIN | OsConstants.POLLHUP)) == 0) break;
                        int n = serialIn.read(buf);
                        if (n < 0) break;
                        synchronized (winConsole) {
                            winConsole.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.US_ASCII));
                            if (winConsole.length() > CONSOLE_LIMIT) {
                                winConsole.delete(0, winConsole.length() - CONSOLE_LIMIT);
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    try { serialIn.close(); } catch (IOException ignored) {}
                }
            }, "UAVF-win-probe-console");
            readerThread.setDaemon(true);
            readerThread.start();

            long deadline = SystemClock.elapsedRealtime() + 45_000;
            while (SystemClock.elapsedRealtime() < deadline && !owner.hasExited(winVm)) {
                boolean ready;
                synchronized (winConsole) {
                    ready = winConsole.indexOf("UAVF_COMPAT_VSOCK_READY") >= 0
                            || winConsole.indexOf("UAVF_COMPAT_VSOCK_ERROR") >= 0;
                }
                if (ready) break;
                Thread.sleep(100);
            }
            boolean guestReady;
            synchronized (winConsole) {
                guestReady = winConsole.indexOf("UAVF_COMPAT_VSOCK_READY") >= 0;
            }
            if (guestReady) {
                try (ParcelFileDescriptor sock = owner.connectVsock(winVm, (int) PORT)) {
                    var fd = sock.getFileDescriptor();
                    long vsockDeadline = SystemClock.elapsedRealtime() + 5000;
                    waitForSocket(fd, OsConstants.POLLOUT, vsockDeadline);
                    FileOutputStream out = new FileOutputStream(fd);
                    out.write(nonce);
                    FileInputStream in = new FileInputStream(fd);
                    byte[] reply = readProof(fd, in, 48, vsockDeadline);
                    ByteBuffer bb = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
                    vsockOk = bb.getInt() == 0x31434155
                            && (bb.getInt() & 3) == 3
                            && MessageDigest.isEqual(nonce, Arrays.copyOfRange(reply, 16, 48));
                    requestProbePoweroff(fd, out);
                }
            } else {
                explicitError = "windows_smp_guest_not_ready";
            }
            long stopDeadline = SystemClock.elapsedRealtime() + 6000;
            while (!owner.hasExited(winVm) && SystemClock.elapsedRealtime() < stopDeadline) {
                Thread.sleep(50);
            }
            if (!owner.hasExited(winVm)) {
                owner.stop(winVm);
                long forceDeadline = SystemClock.elapsedRealtime() + 4000;
                while (!owner.hasExited(winVm) && SystemClock.elapsedRealtime() < forceDeadline) {
                    Thread.sleep(50);
                }
            }
        } catch (Throwable error) {
            explicitError = description(error);
        } finally {
            stopReader[0] = true;
            if (owner != null) {
                if (winVm != null) {
                    try {
                        if (!owner.hasExited(winVm)) owner.stop(winVm);
                    } catch (Throwable ignored) {}
                }
                owner.close();
            }
            if (outPipe != null) { closeQuietly(outPipe[0]); closeQuietly(outPipe[1]); }
            if (inPipe != null) { closeQuietly(inPipe[0]); closeQuietly(inPipe[1]); }
            if (logPipe != null) { closeQuietly(logPipe[0]); closeQuietly(logPipe[1]); }
            if (readerThread != null) {
                try { readerThread.join(600); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        }
        String serialSnapshot;
        synchronized (winConsole) { serialSnapshot = winConsole.toString(); }
        var evidence = com.example.winavf.diagnostics.WindowsProbeEvidence.parse(
                serialSnapshot, binderOk, vsockOk, hostCpus, explicitError);
        if (evidence.passed()) {
            diagnostics.record(Stage.WINDOWS_BOOT, Status.PASS, "WINDOWS_SMP_ACPI_VERIFIED", evidence.formatDetail());
        } else if (evidence.passedSingleCpuOnly()) {
            diagnostics.record(Stage.WINDOWS_BOOT, Status.UNSUPPORTED, "WINDOWS_SMP_SINGLE_CPU_ONLY", evidence.formatDetail());
        } else {
            diagnostics.record(Stage.WINDOWS_BOOT, Status.FAIL, evidence.failureCode(), evidence.formatDetail());
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try { pfd.close(); } catch (IOException ignored) {}
        }
    }

    private byte[] receiveAvcProof(java.io.FileDescriptor fd, FileInputStream input, FileOutputStream output) {
        long deadline = SystemClock.elapsedRealtime() + 7000;
        try {
            waitForSocket(fd, OsConstants.POLLOUT, deadline);
            output.write("UACAVC01".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            int length = ByteBuffer.wrap(readProof(fd, input, 4, deadline)).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (length <= 0 || length > AvcCompatibilityProof.MAX_BYTES) {
                diagnostics.record(Stage.H264_TRANSPORT, Status.FAIL, "AVC_GUEST_PAYLOAD_INVALID",
                        "Guest encoder returned " + Integer.toUnsignedString(length) + " bytes.");
                return null;
            }
            return readProof(fd, input, length, deadline);
        } catch (Exception error) {
            diagnostics.record(Stage.H264_TRANSPORT, Status.FAIL, "AVC_GUEST_RESPONSE_MISSING", description(error));
            return null;
        }
    }

    private void verifyAvc(byte[] video) {
        try {
            String decoder = AvcCompatibilityProof.decode(video);
            diagnostics.record(Stage.H264_TRANSPORT, Status.PASS, "AVC_DECODED_PIXELS_VERIFIED",
                    "Android decoder " + decoder + " verified both guest-encoded UVF1 frames.");
        } catch (java.net.SocketTimeoutException error) {
            diagnostics.record(Stage.H264_TRANSPORT, Status.TIMEOUT, "AVC_DECODER_TIMEOUT", description(error));
        } catch (Exception error) {
            diagnostics.record(Stage.H264_TRANSPORT, Status.FAIL, "AVC_DECODE_PROOF_FAILED", description(error));
        }
    }

    private void receiveRendererProof(java.io.FileDescriptor fd, FileInputStream input, FileOutputStream output,
                                      Stage stage) {
        long deadline = SystemClock.elapsedRealtime() + 14_000;
        boolean softpipe = stage == Stage.SOFTPIPE;
        String name = softpipe ? "softpipe" : "llvmpipe";
        try {
            waitForSocket(fd, OsConstants.POLLOUT, deadline);
            output.write((softpipe ? "UACGFX02" : "UACGFX01").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            int result = ByteBuffer.wrap(readProof(fd, input, 4, deadline)).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (result == 0) {
                diagnostics.record(stage, Status.PASS, softpipe ? "SOFTPIPE_PIXEL_READBACK" : "LLVMPIPE_PIXEL_READBACK",
                        "Guest " + name + " rendered both reference triangles and verified the resulting pixels.");
            } else {
                String code = switch (result) {
                    case 1 -> "RENDERER_PROBE_NOT_BUNDLED";
                    case 2 -> "RENDERER_CPU_FEATURES_UNAVAILABLE";
                    case 3 -> "RENDERER_PROCESS_START_FAILED";
                    case 4 -> "RENDERER_PIXEL_CHECK_FAILED";
                    case 0x10e -> "RENDERER_PROOF_TIMEOUT";
                    default -> "RENDERER_PROOF_CRASH";
                };
                diagnostics.record(stage, result == 0x10e ? Status.TIMEOUT : Status.FAIL,
                        code, "Guest renderer probe returned " + Integer.toUnsignedString(result) + ".");
            }
        } catch (Exception error) {
            diagnostics.record(stage, Status.FAIL, "RENDERER_RESPONSE_MISSING", description(error));
        }
    }

    private byte[] receiveMediaProof(java.io.FileDescriptor fd, FileInputStream input, FileOutputStream output) {
        long deadline = SystemClock.elapsedRealtime() + 3000;
        try {
            waitForSocket(fd, OsConstants.POLLOUT, deadline);
            output.write("UACIO001".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            output.write(DisplayConnection.packet(1, 0, 29, 17));
            output.write(DisplayConnection.packet(3, 1, 'a', 0));
            output.write(DisplayConnection.packet(3, 0, 'a', 0));
            byte[] ack = readProof(fd, input, 4, deadline);
            boolean inputReceived = Arrays.equals(ack, new byte[]{'U','A','C','K'});
            diagnostics.record(Stage.INPUT_TRANSPORT, inputReceived ? Status.PASS : Status.FAIL,
                    inputReceived ? "UIN1_EVENTS_RECEIVED" : "UIN1_EVENT_MISMATCH",
                    "Guest verified the pointer and key press/release packets sent over AVF.");
            return readProof(fd, input, 16 + 960 * 4, deadline);
        } catch (Exception error) {
            if (diagnostics.result(Stage.INPUT_TRANSPORT).status() == Status.NOT_TESTED) {
                diagnostics.record(Stage.INPUT_TRANSPORT, Status.FAIL, "UIN1_RESPONSE_MISSING", description(error));
            }
            diagnostics.record(Stage.AUDIO_TRANSPORT, Status.FAIL, "PCM_RESPONSE_MISSING", description(error));
            return null;
        }
    }

    private void verifyAudio(byte[] audio) {
        try {
            UbuntuAudioBridge.verifyTestPcm(audio);
            diagnostics.record(Stage.AUDIO_TRANSPORT, Status.PASS, "PCM_PLAYBACK_ADVANCED",
                    "Guest stereo PCM matched the reference and Android AudioTrack consumed frames.");
        } catch (Exception error) {
            diagnostics.record(Stage.AUDIO_TRANSPORT, Status.FAIL, "PCM_PLAYBACK_FAILED", description(error));
        }
    }

    private static void requestProbePoweroff(java.io.FileDescriptor fd, FileOutputStream output) throws Exception {
        // Legacy test guests can close after the nonce response.
        try {
            waitForSocket(fd, OsConstants.POLLOUT, SystemClock.elapsedRealtime() + 1000);
            output.write("UACSTOP2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (IOException ignored) { }
    }

    private static byte[] readProof(java.io.FileDescriptor fd, FileInputStream input, int length, long deadline)
            throws Exception {
        byte[] result = new byte[length];
        for (int offset = 0; offset < length;) {
            waitForSocket(fd, OsConstants.POLLIN, deadline);
            int read = input.read(result, offset, length - offset);
            if (read < 0) throw new IOException("Truncated diagnostic transport response.");
            offset += read;
        }
        return result;
    }

    private static void waitForSocket(java.io.FileDescriptor fd, int event, long deadline) throws Exception {
        long remaining = deadline - SystemClock.elapsedRealtime();
        var poll = new StructPollfd();
        poll.fd = fd;
        poll.events = (short)event;
        if (remaining <= 0 || Os.poll(new StructPollfd[]{poll}, (int)remaining) == 0)
            throw new IOException("The vsock challenge timed out.");
        if ((poll.revents & event) == 0)
            throw new IOException("The vsock channel closed before completing the challenge.");
    }

    private static boolean verifyWitness(File path, byte[] nonce) throws IOException {
        byte[] expected = nonce.clone();
        for (int i = 0; i < expected.length; i++)
            expected[i] ^= (byte)0xa5;
        try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
            byte[] actual = new byte[nonce.length];
            file.seek(CHALLENGE_OFFSET);
            file.readFully(actual);
            if (!Arrays.equals(actual, nonce))
                return false;
            file.seek(WITNESS_OFFSET);
            file.readFully(actual);
            return Arrays.equals(actual, expected);
        }
    }

    private void readConsole(InputStream stream) {
        try {
            byte[] data = new byte[2048];
            // AVF may keep the console pipe open after STATUS_STOPPED. Closing
            // its InputStream from another thread does not reliably unblock a
            // read already in progress. Poll first so cancellation is bounded.
            while (!consoleReadCancelled) {
                if (stream instanceof FileInputStream file) {
                    StructPollfd descriptor = new StructPollfd();
                    descriptor.fd = file.getFD();
                    descriptor.events = (short)OsConstants.POLLIN;
                    if (Os.poll(new StructPollfd[]{descriptor}, 100) == 0) continue;
                    if (consoleReadCancelled) break;
                    if ((descriptor.revents & (OsConstants.POLLIN | OsConstants.POLLHUP)) == 0)
                        break;
                } else if (stream.available() == 0) {
                    Thread.sleep(50);
                    continue;
                }
                int n = stream.read(data);
                if (n < 0) break;
                synchronized (console) {
                    console.append(new String(data, 0, n, java.nio.charset.StandardCharsets.US_ASCII));
                    if (console.length() > CONSOLE_LIMIT)
                        console.delete(0, console.length() - CONSOLE_LIMIT);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // AVF closes the console when the test VM stops.
        }
    }

    private boolean observed(String marker) {
        synchronized (console) {
            return console.indexOf(marker) >= 0;
        }
    }

    String consoleTail() {
        synchronized (console) {
            return console.toString();
        }
    }

    private static boolean running(Object vm) throws Exception {
        return (int)invoke(vm, "getStatus") == vm.getClass().getField("STATUS_RUNNING").getInt(null);
    }

    private static boolean exited(Object vm) throws Exception {
        // Unknown status and reflection failures never authorize deletion.
        int status = (int)invoke(vm, "getStatus");
        return status == vm.getClass().getField("STATUS_STOPPED").getInt(null);
    }

    private static boolean awaitExited(Object vm, long timeout) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        do {
            if (exited(vm))
                return true;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    private static Object invoke(Object object, String name) throws Exception {
        return AvfCapabilities.required(object, name);
    }

    private static Object invoke(Object object, String name, Class<?> type, Object value) throws Exception {
        return AvfCapabilities.required(object, name, type, value);
    }

    private void startGuest(Object vm) throws Exception {
        try {
            invoke(vm, "run");
        } catch (Exception error) {
            diagnostics.record(Stage.LINUX_KERNEL, Status.FAIL, "AVF_START_FAILED", description(error));
            throw error;
        }
    }

    private static String description(Throwable error) {
        while (error instanceof InvocationTargetException && error.getCause() != null)
            error = error.getCause();
        return error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
    }
}
