// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.diagnostics.DiagnosticRun.Stage;
import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Owns an experimental first boot independently of the Activity and its Surface. */
final class WindowsSetupRuntime {
    private static final String TAG = "UAVF-Windows-Setup";
    private static final String WRAPPER = "u-boot-wrapper-v24.Image";
    private static final String WRAPPER_SHA =
            "93EDA7C4BD54C33F85ADA6F05158C74EC6F5C3232F5CBA73846E5B442895F234";
    // Raw AVF DeathReason values verified against guest shutdown and reboot on Tab S11.
    private static final int AVF_REBOOT = 5;
    private static final int AVF_SHUTDOWN = 3;
    private static final String POST_INSTALL_STARTS = "post_install_starts";

    enum Phase { VERIFYING, BOOTING, WAITING_DISPLAY, DISPLAYING, DISPLAY_UNAVAILABLE, STOPPING, STOPPED, FAILED }
    enum Boot { PREVIEW, READ_ONLY_SETUP, INSTALL, INSTALLED, RECOVERY }

    private final Context context;
    private final Boot boot;
    private final boolean postInstallStart;
    private volatile Phase phase = Phase.VERIFYING;
    private volatile String error = "";
    private boolean stopRequested;
    private boolean started;
    private boolean exited;
    private boolean displayed;
    private AvfLaunchProfile effectiveAvf;
    private String diskFirmware;
    private boolean manualDisplayRetry;
    private boolean stateQueryFailed;
    private volatile boolean continueInstalled;
    private volatile boolean restarting;
    private boolean restartAfterStop;
    private final boolean rebootSuccessor;
    private volatile int deathReason = -1;
    private boolean observingDeath;
    private int deadPolls;
    private WindowsAvfOwner avf;
    private volatile AvfAttemptFailure avfFailure;
    AvfAttemptFailure avfFailure() { return avfFailure; }
    private WindowsKdUart transport;
    private Object vm;
    private volatile Object retainedAfterStopFailure;

    WindowsSetupRuntime(Context context, Boot boot) {
        this(context, boot, false);
    }

    WindowsSetupRuntime(Context context, Boot boot, boolean rebootSuccessor) {
        this.context = context.getApplicationContext();
        this.boot = boot;
        this.rebootSuccessor = rebootSuccessor;
        this.postInstallStart = boot == Boot.INSTALLED && startupPreferences().getInt(POST_INSTALL_STARTS, 0) > 0;
    }

    static boolean available(Context context) {
        return WindowsSetupDisk.available()
                && WindowsSetupDisk.installToolsAvailable(context)
                && WindowsKdUart.available(new File(context.getApplicationInfo().nativeLibraryDir));
    }

    Phase phase() { return phase; }
    String error() { return error; }
    boolean active() { return phase != Phase.STOPPED && phase != Phase.FAILED; }
    boolean continueInstalled() { return continueInstalled; }
    boolean restarting() { return restarting; }
    boolean rebootSuccessor() { return rebootSuccessor; }
    boolean installing() { return boot == Boot.INSTALL; }
    boolean setupEnvironment() { return boot != Boot.INSTALLED; }
    boolean postInstallStart() { return postInstallStart; }
    boolean hasRetainedVm() { return retainedAfterStopFailure != null; }

    private android.content.SharedPreferences startupPreferences() {
        return context.getSharedPreferences("windows_startup", Context.MODE_PRIVATE);
    }

    synchronized void start(Runnable ended) {
        if (started) return;
        started = true;
        new Thread(() -> {
            run();
            ended.run();
        }, "U-AVF-Windows-Setup-owner").start();
    }

    private void run() {
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
                task -> new Thread(task, "U-AVF-Windows-Setup-monitor"));
        Path recoveryStaging = null;
        var avfStage = Stage.VM_CONFIG;
        boolean createCalled = false;
        try {
            File disk = WindowsSetupDisk.workspace(context).toFile();
            if (!Files.isRegularFile(disk.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Prepared Windows Setup disk is missing");
            }
            boolean recovery = boot == Boot.RECOVERY;
            if (recovery || boot == Boot.INSTALLED) {
                WindowsSetupDisk.verifyInstalledBcd(disk.toPath(), WindowsSetupLayout.inspect(disk.toPath()));
            } else {
                WindowsSetupDisk.verifyFreshGpt(disk.toPath());
            }
            var profile = WindowsSetupDisk.verifyBootFiles(context, disk.toPath());
            diskFirmware = WindowsSetupDisk.firmwareEvidence(disk.toPath());
            Log.i(TAG, "Windows ESP firmware readback=" + diskFirmware);
            boolean setupMedia = boot != Boot.INSTALLED && !recovery;
            boolean guided = setupMedia && profile.guided();
            if (setupMedia) WindowsSetupDisk.verifyInstallTools(context, disk.toPath(), false);
            if (profile.matchHostCpus() && Runtime.getRuntime().availableProcessors() != 8)
                throw new IOException("The verified Windows SMP profile requires eight host CPUs");
            long available = context.getFilesDir().getUsableSpace();
            if (available <= WindowsSetupDisk.RESERVE_BYTES) {
                throw new IOException("Windows Setup is at the storage reserve");
            }
            if (boot == Boot.INSTALL && !guided) {
                throw new IOException("Automatic Windows Setup requires the guided WinPE");
            }
            if (boot == Boot.INSTALL && available < WindowsSetupDisk.requiredInstallFreeBytes()) {
                throw new IOException("Not enough storage: automatic Windows Setup requires at least "
                        + (WindowsSetupDisk.requiredInstallFreeBytes() / (1024L * 1024 * 1024))
                        + " GiB free after preparation");
            }
            File directory = new File(context.getFilesDir(), "windows-setup-runtime");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create Windows runtime");
            File wrapper = verifiedWrapper(directory);
            File recoveryDisk = null;
            if (recovery) {
                WindowsSetupDisk.requireUnapprovedSetup(disk.toPath());
                var media = new WindowsWorkspaceMedia(context, MainActivity.workspacePreferences(context, 0));
                var iso = media.selectedIso();
                if (iso == null) throw new IOException("Select a supported Windows ISO before starting recovery.");
                recoveryStaging = Files.createTempDirectory(directory.toPath(), "recovery-");
                try (var source = context.getContentResolver().openFileDescriptor(iso, "r")) {
                    if (source == null) throw new IOException("The selected Windows ISO could not be opened.");
                    recoveryDisk = WindowsSetupDisk.prepareRecovery(context, source, recoveryStaging).toFile();
                }
            }
            File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
            var baseline = new AvfLaunchProfile(4L << 30,
                    profile.matchHostCpus() ? AvfLaunchProfile.MATCH_HOST : AvfLaunchProfile.ONE_CPU);
            effectiveAvf = boot == Boot.INSTALLED ? AvfLaunchProfile.windows(context, diskFirmware, baseline) : baseline;
            avf = new WindowsAvfOwner(WindowsAvfOwner.rawConfig(context, wrapper, disk,
                    effectiveAvf.memoryBytes(), AvfLaunchProfile.MATCH_HOST.equals(effectiveAvf.topology()),
                    boot == Boot.READ_ONLY_SETUP, recoveryDisk));
            try (var uart = new WindowsKdUart(nativeDir, directory)) {
                synchronized (this) {
                    if (stopRequested) return;
                    if (guided) {
                        if (boot == Boot.READ_ONLY_SETUP) {
                            // WinPE switches to guided installation when this file exists.
                            WindowsSetupDisk.requireUnapprovedSetup(disk.toPath());
                        } else {
                            WindowsSetupDisk.setInstallApproval(disk.toPath(), false);
                            if (boot == Boot.INSTALL) WindowsSetupDisk.setInstallApproval(disk.toPath(), true);
                        }
                    }
                    transport = uart;
                    avfStage = Stage.VM_CREATE;
                    vm = uart.createVm(avf);
                    createCalled = true;
                    try {
                        avf.observeDeath(vm, reason -> {
                            deathReason = reason;
                            Log.i(TAG, "Windows AVF death reason=" + reason);
                        });
                        observingDeath = true;
                        Log.i(TAG, "Windows AVF death callback registered");
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError absent) {
                        Log.w(TAG, "Windows AVF death callback unavailable", absent);
                    }
                    avfStage = Stage.VM_START;
                    avf.start(vm);
                    phase = Phase.BOOTING;
                }
                watchdog.scheduleWithFixedDelay(this::checkGuest, 1, 1, TimeUnit.SECONDS);
                watchdog.schedule(this::checkBootDeadline,
                        postInstallStart ? 600_000 : WindowsKdUart.BOOT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                uart.serve(() -> {
                    synchronized (this) {
                        if (!stopRequested && error.isEmpty()) phase = Phase.WAITING_DISPLAY;
                    }
                }, profile.matchHostCpus());
                synchronized (this) {
                    if (!stopRequested && !exited && error.isEmpty()) throw new IOException("Windows Setup UART ended");
                }
            }
        } catch (Exception | LinkageError failure) {
            boolean unexpected;
            synchronized (this) {
                unexpected = !stopRequested && !exited && error.isEmpty();
                if (unexpected) {
                    if (failure instanceof AvfCapabilities.Failure api) {
                        avfFailure = new AvfAttemptFailure(avfStage, "WINDOWS", createCalled
                                || (avfStage == Stage.VM_CREATE
                                && api.targetInvoked), api);
                    }
                    error = rootMessage(failure);
                }
            }
            if (unexpected) Log.w(TAG, "Windows Setup owner exited", failure);
        } finally {
            watchdog.shutdownNow();
            Object stoppingVm;
            boolean auditInstalled;
            synchronized (this) {
                stoppingVm = exited ? null : vm;
                auditInstalled = (boot == Boot.INSTALL || restarting) && exited && !stopRequested && error.isEmpty();
                vm = null;
                transport = null;
                phase = Phase.STOPPING;
            }
            if (stoppingVm != null) {
                try { avf.stop(stoppingVm); }
                catch (Exception failure) {
                    if (error.isEmpty()) error = rootMessage(failure);
                    Log.w(TAG, "Windows Setup VM stop failed", failure);
                    synchronized (this) { retainedAfterStopFailure = stoppingVm; }
                }
            }
            if (recoveryStaging != null && retainedAfterStopFailure == null) {
                try (var files = Files.walk(recoveryStaging)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
                } catch (IOException cleanup) {
                    Log.w(TAG, "Could not delete the temporary Windows recovery disk", cleanup);
                }
            }
            boolean installedVerified = false;
            if (auditInstalled) {
                try {
                    var disk = WindowsSetupDisk.workspace(context);
                    WindowsSetupDisk.verifyInstalledBcd(disk, WindowsSetupLayout.inspect(disk));
                    if (boot == Boot.INSTALL) startupPreferences().edit().putInt(POST_INSTALL_STARTS, 2).apply();
                    installedVerified = true;
                    Log.i(TAG, "Windows installed boot verified after " + (restarting ? "reboot" : "installation"));
                } catch (IOException | LinkageError failure) {
                    synchronized (this) {
                        if (!stopRequested) error = rootMessage(failure);
                    }
                    Log.w(TAG, "Windows Setup exited without a verified installed boot", failure);
                }
            }
            synchronized (this) {
                if (restartAfterStop && retainedAfterStopFailure == null && error.isEmpty()) {
                    restarting = true;
                    continueInstalled = true;
                } else {
                    continueInstalled = installedVerified && !stopRequested;
                }
                phase = error.isEmpty() ? Phase.STOPPED : Phase.FAILED;
            }
        }
    }

    private void checkBootDeadline() {
        if (phase != Phase.BOOTING) return;
        var directory = new File(context.getFilesDir(), "windows-setup-runtime");
        Log.w(TAG, "Windows kernel handshake timed out: " + WindowsKdUart.bootEvidence(directory));
        if (phase == Phase.BOOTING) fail("Windows did not confirm kernel startup within the boot deadline");
    }

    private void checkGuest() {
        Object current;
        synchronized (this) {
            if (!active() || stopRequested || exited || vm == null) return;
            current = vm;
        }
        try {
            if (avf.hasExited(current)) {
                synchronized (this) {
                    if (vm != current || stopRequested) return;
                    if (observingDeath && deathReason < 0 && deadPolls++ == 0) return;
                    exited = true;
                    restarting = boot == Boot.INSTALLED && deathReason == AVF_REBOOT
                            && (!rebootSuccessor || displayed);
                    if (!restarting && !displayed && boot != Boot.INSTALL && error.isEmpty())
                        error = "AVF exited before the first Windows frame";
                    else if (!restarting && displayed && boot == Boot.INSTALLED && error.isEmpty()
                            && deathReason >= 0 && deathReason != AVF_SHUTDOWN)
                        error = "Windows VM ended unexpectedly (AVF reason " + deathReason + ")";
                    phase = Phase.STOPPING;
                    if (transport != null) transport.close();
                }
                Log.i(TAG, "Windows AVF reached DEAD");
                return;
            }
            stateQueryFailed = false;
        } catch (ReflectiveOperationException failure) {
            if (!stateQueryFailed) Log.w(TAG, "Cannot verify Windows AVF state", failure);
            stateQueryFailed = true;
        }
        if (context.getFilesDir().getUsableSpace() < WindowsSetupDisk.RESERVE_BYTES) {
            fail("Windows Setup stopped at the storage reserve");
        }
    }

    private synchronized void fail(String detail) {
        if (stopRequested || !active()) return;
        error = detail;
        phase = Phase.STOPPING;
        if (transport != null) transport.close();
    }

    synchronized boolean displayReady() {
        if (phase != Phase.WAITING_DISPLAY && phase != Phase.DISPLAYING) return false;
        if (!displayed && boot == Boot.INSTALLED && effectiveAvf != null) {
            AvfLaunchProfile.saveWindows(context, diskFirmware, effectiveAvf);
        }
        if (!displayed && postInstallStart) {
            var preferences = startupPreferences();
            int remaining = preferences.getInt(POST_INSTALL_STARTS, 0);
            if (remaining > 0) preferences.edit().putInt(POST_INSTALL_STARTS, remaining - 1).apply();
        }
        displayed = true;
        phase = Phase.DISPLAYING;
        return true;
    }

    synchronized void displayFailed(boolean manualRetry) {
        if (phase != Phase.WAITING_DISPLAY && phase != Phase.DISPLAYING) return;
        manualDisplayRetry = manualRetry;
        phase = Phase.DISPLAY_UNAVAILABLE;
    }

    synchronized boolean manualDisplayRetry() { return manualDisplayRetry; }

    synchronized boolean retryDisplay() {
        if (phase != Phase.DISPLAY_UNAVAILABLE) return false;
        manualDisplayRetry = false;
        phase = Phase.WAITING_DISPLAY;
        return true;
    }

    synchronized boolean hasDisplayedFrame() { return displayed; }

    synchronized void stop() {
        restartAfterStop = false;
        requestStop();
    }

    synchronized void restartInstalled() {
        if (boot != Boot.INSTALLED || phase != Phase.DISPLAYING) return;
        restartAfterStop = true;
        requestStop();
    }

    private void requestStop() {
        stopRequested = true;
        continueInstalled = false;
        if (retainedAfterStopFailure != null) {
            try {
                if (!avf.hasExited(retainedAfterStopFailure)) avf.stop(retainedAfterStopFailure);
                retainedAfterStopFailure = null;
                phase = Phase.STOPPED;
            } catch (Exception failure) {
                Log.w(TAG, "Windows VM stop retry failed", failure);
            }
            return;
        }
        if (!active()) return;
        phase = Phase.STOPPING;
        if (transport != null) transport.close();
    }

    /** Adapter for the existing H.264 receiver's app-owned AVF connection. */
    public ParcelFileDescriptor connectVsock(long port) throws IOException, ReflectiveOperationException {
        Object current;
        synchronized (this) {
            if (port != 4055 || (phase != Phase.WAITING_DISPLAY && phase != Phase.DISPLAYING) || vm == null) {
                throw new IOException("Windows Setup display socket is unavailable");
            }
            current = vm;
        }
        return avf.connectVsock(current, (int) port);
    }

    private File verifiedWrapper(File directory) throws Exception {
        byte[] bytes;
        try (var input = context.getAssets().open(WRAPPER)) {
            bytes = input.readNBytes(1430913);
        }
        if (bytes.length != 1430912 || !WRAPPER_SHA.equals(HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))) {
            throw new IOException("Unexpected Windows Setup wrapper identity");
        }
        File file = new File(directory, WRAPPER);
        Files.write(file.toPath(), bytes, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        return file;
    }

    private static String rootMessage(Throwable cause) {
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
