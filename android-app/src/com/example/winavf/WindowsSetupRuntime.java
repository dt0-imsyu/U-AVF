// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import com.example.winavf.components.ComponentCatalog;
import com.example.winavf.components.ComponentManager;
import com.example.winavf.windows.WindowsDriverManifest;
import com.example.winavf.windows.WindowsDriverSyncImage;
import com.example.winavf.windows.WindowsInstallerProgress;
import com.example.winavf.windows.WindowsWorkspaceConfig;
import java.io.Closeable;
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
    private WindowsKdUart transport;
    private Object vm;
    private volatile Object retainedAfterStopFailure;
    private volatile WindowsInstallerProgress.Snapshot liveProgress;
    private volatile WindowsDriverManifest.Manifest activeDriverManifest;
    private volatile String mavkBridgeState = "idle"; // idle | starting | connected | failed | disabled
    private volatile String mavkBridgeError = "";
    private final long startedElapsedMs = SystemClock.elapsedRealtime();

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
    WindowsInstallerProgress.Snapshot installerSnapshot() { return liveProgress; }
    long elapsedSeconds() { return Math.max(0L, (SystemClock.elapsedRealtime() - startedElapsedMs) / 1000L); }
    WindowsDriverManifest.Manifest activeDriverManifest() { return activeDriverManifest; }
    String mavkBridgeState() { return mavkBridgeState; }
    String mavkBridgeError() { return mavkBridgeError; }

    void reportMavkBridgeState(String state, String errorDetail) {
        this.mavkBridgeState = state == null ? "idle" : state;
        this.mavkBridgeError = errorDetail == null ? "" : errorDetail;
        OpenAvfHost host = OpenAvfHost.active();
        if (host != null) host.onJavaStateChanged();
    }

    private android.content.SharedPreferences startupPreferences() {
        return context.getSharedPreferences("windows_startup", Context.MODE_PRIVATE);
    }

    synchronized void start(Runnable ended) {
        if (started) return;
        started = true;
        registerDiagReceiver();
        new Thread(() -> {
            Closeable qaBridge = startQaBridge();
            try {
                run();
            } finally {
                closeQaBridge(qaBridge);
                unregisterDiagReceiver();
                ended.run();
            }
        }, "U-AVF-Windows-Setup-owner").start();
    }

    private Closeable startQaBridge() {
        if (boot != Boot.INSTALLED || !WindowsAvfOwner.isDebuggableQa(context)) {
            return null;
        }
        try {
            // The release compiler omits this class outside debuggable QA builds.
            return (Closeable) Class.forName("com.example.winavf.WindowsQaSshBridge")
                    .getDeclaredMethod("open", WindowsSetupRuntime.class).invoke(null, this);
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not start QA bridge", error);
            return null;
        }
    }

    private static void closeQaBridge(Closeable bridge) {
        if (bridge == null) return;
        try { bridge.close(); }
        catch (IOException error) { Log.w(TAG, "Could not close QA bridge", error); }
    }

    private android.content.BroadcastReceiver diagReceiver;
    private final java.util.concurrent.atomic.AtomicBoolean diagBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private static final String QA_DRIVER_UPGRADE = "STAGE_QA_DRIVER";
    private static final String QA_SIGNED_INSTALL = "INSTALL_QA_DRIVER";
    // The installed QA relay predates the restricted protocol. Allow this fixed
    // bootstrap request only from the signed, debuggable QA owner.
    private static final String QA_DRIVER_COMMAND = "EXEC powershell.exe -NoProfile -NonInteractive -Command "
            + "\"$ErrorActionPreference='Stop'; $v=@(Get-Volume -FileSystemLabel 'UAVFGPU' | Where-Object DriveLetter); "
            + "if($v.Count -ne 1){throw 'QA staging volume missing or ambiguous'}; "
            + "if(!(Get-PnpDevice -PresentOnly | Where-Object InstanceId -Like 'ACPI\\UAV0001\\*')){throw 'QA adapter missing'}; "
            + "$d=$v[0].DriveLetter+':\\'; $inf=Join-Path $d 'uavfgpu.inf'; $cat=Join-Path $d 'uavfgpu.cat'; "
            + "$sig=Get-AuthenticodeSignature -LiteralPath $cat; "
            + "if($sig.Status -ne 'Valid' -or $sig.SignerCertificate.Thumbprint -ne '5B34EA0AB968491A57960DB3B3DD000003CB1F1B'){throw 'QA catalog signature rejected'}; "
            + "if(!(Select-String -LiteralPath $inf -Pattern '^DriverVer=12/07/2026,1[.]3[.]0[.]10$' -Quiet)){throw 'Unexpected QA driver version'}; "
            + "& pnputil.exe /add-driver $inf /install; exit $LASTEXITCODE\"";

    private void registerDiagReceiver() {
        if ((context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        try {
            var receiver = new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, android.content.Intent intent) {
                    String query = intent == null ? null : intent.getStringExtra("query");
                    boolean maintenance = (QA_DRIVER_UPGRADE.equals(query) || QA_SIGNED_INSTALL.equals(query)
                            || "SHUTDOWN".equals(query) || "RESTART".equals(query) || "STATUS".equals(query))
                            && (installedBoot() || (recoveryBoot() &&
                                    (QA_SIGNED_INSTALL.equals(query) || "RESTART".equals(query))))
                            && "com.example.winavf.releaseqa".equals(context.getPackageName());
                    if (!maintenance && !"PING".equals(query) && !"UMD_LOG".equals(query) && !"CRASHES".equals(query)) return;
                    if (!diagBusy.compareAndSet(false, true)) return;
                    new Thread(() -> {
                        try { readVsockDiagnostics(query); }
                        finally { diagBusy.set(false); }
                    }, "U-AVF-WinDiag").start();
                }
            };
            context.registerReceiver(receiver, new android.content.IntentFilter("com.example.winavf.WIN_DIAG_READ"),
                    "android.permission.DUMP", null, Context.RECEIVER_EXPORTED);
            diagReceiver = receiver;
        } catch (Exception e) {
            Log.w("UAVF-WinDiag", "Failed to register diag receiver", e);
        }
    }

    private void unregisterDiagReceiver() {
        var r = diagReceiver;
        diagReceiver = null;
        if (r != null) {
            try { context.unregisterReceiver(r); } catch (Exception ignored) {}
        }
    }

    private void readVsockDiagnostics(String query) {
        File outFile = new File(context.getFilesDir(), "win-diag-out.txt");
        try (ParcelFileDescriptor pfd = connectVsock(4056L)) {
            var fd = pfd.getFileDescriptor();
            boolean legacyUpgrade = QA_DRIVER_UPGRADE.equals(query);
            boolean signedInstall = QA_SIGNED_INSTALL.equals(query);
            boolean upgrade = legacyUpgrade || signedInstall;
            long deadline = android.os.SystemClock.elapsedRealtime() + (upgrade ? 90_000 : 10_000);
            String wireQuery = legacyUpgrade ? QA_DRIVER_COMMAND : signedInstall ? "INSTALL_DRIVER" : query;
            byte[] request = (wireQuery + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            var ready = new android.system.StructPollfd();
            ready.fd = fd;
            ready.events = (short) android.system.OsConstants.POLLOUT;
            waitForDiagnosticSocket(ready, deadline);
            if (android.system.Os.write(fd, request, 0, request.length) != request.length) {
                throw new IOException("Incomplete Windows diagnostic request");
            }
            var buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            ready.events = (short) android.system.OsConstants.POLLIN;
            while (buf.size() < 262144) {
                waitForDiagnosticSocket(ready, deadline);
                int count = android.system.Os.read(fd, chunk, 0, Math.min(chunk.length, 262144 - buf.size()));
                if (count <= 0) break;
                buf.write(chunk, 0, count);
            }
            byte[] data = buf.toByteArray();
            Files.write(outFile.toPath(), data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Log.i("UAVF-WinDiag", "READ bytes=" + data.length + " query=" + query);
        } catch (Exception e) {
            String err = "ERR " + e.getClass().getSimpleName() + ": " + rootMessage(e) + "\n";
            try {
                Files.write(outFile.toPath(), err.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (Exception ignored) {}
            Log.w("UAVF-WinDiag", "READ_ERR query=" + query + " err=" + err.trim());
        }
    }

    private static void waitForDiagnosticSocket(android.system.StructPollfd ready, long deadline)
            throws android.system.ErrnoException, IOException {
        long remaining = deadline - android.os.SystemClock.elapsedRealtime();
        if (remaining <= 0 || android.system.Os.poll(new android.system.StructPollfd[]{ready}, (int) remaining) == 0) {
            throw new java.net.SocketTimeoutException("Windows diagnostic response timed out");
        }
    }

    private static void saveRecoveryReport(Path staging) {
        Path report = staging.getParent().resolve("qa-recovery-boot.log");
        try {
            Files.deleteIfExists(report);
            Path disk = staging.resolve("recovery.raw");
            if (!Files.isRegularFile(disk)) return;
            try (var volume = Fat32Volume.open(disk.toFile())) {
                if (!volume.exists("QA-BOOT.LOG")) return;
                byte[] data = volume.readFile(32 * 1024L, "QA-BOOT.LOG");
                Files.write(report, data, StandardOpenOption.CREATE_NEW);
                Log.i(TAG, "Saved WinPE QA recovery report, bytes=" + data.length);
            }
        } catch (IOException error) {
            Log.w(TAG, "Could not read the WinPE QA recovery report", error);
        }
    }

    private void run() {
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
                task -> new Thread(task, "U-AVF-Windows-Setup-monitor"));
        Path recoveryStaging = null;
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
            WindowsWorkspaceConfig.Config wsCfg = WindowsWorkspaceConfig.load(context.getFilesDir());
            boolean useMatchHost = profile.matchHostCpus() && !wsCfg.oneCpu();
            int hostCpus = Runtime.getRuntime().availableProcessors();
            if (useMatchHost && (hostCpus < 2 || hostCpus > 16))
                throw new IOException("The verified Windows SMP profile requires 2..16 host CPUs (found " + hostCpus + ")");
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
            long hostTotalRam = 0L;
            try {
                var am = context.getSystemService(android.app.ActivityManager.class);
                if (am != null) {
                    var mi = new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    hostTotalRam = mi.totalMem;
                }
            } catch (RuntimeException ignored) {}
            int safeRamGib = WindowsWorkspaceConfig.safeRamGib(wsCfg.ramGib(), hostTotalRam);
            if (safeRamGib != wsCfg.ramGib()) {
                Log.w(TAG, "Clamped Windows VM RAM from " + wsCfg.ramGib()
                        + " GiB to safe " + safeRamGib + " GiB (host total=" + (hostTotalRam >> 20) + " MiB)");
            }
            long configuredRamBytes = safeRamGib * (1L << 30);
            var baseline = new AvfLaunchProfile(boot == Boot.INSTALLED ? configuredRamBytes : (4L << 30),
                    useMatchHost ? AvfLaunchProfile.MATCH_HOST : AvfLaunchProfile.ONE_CPU);
            effectiveAvf = boot == Boot.INSTALLED ? AvfLaunchProfile.windows(context, diskFirmware, baseline) : baseline;
            boolean networkEnabled = boot == Boot.INSTALLED && wsCfg.networkEnabled();
            File driverSyncDisk = prepareDriverSyncDiskIfNeeded(wsCfg);
            boolean useHugepages = true;
            avf = new WindowsAvfOwner(WindowsAvfOwner.rawConfig(context, wrapper, disk,
                    effectiveAvf.memoryBytes(), AvfLaunchProfile.MATCH_HOST.equals(effectiveAvf.topology()),
                    boot == Boot.READ_ONLY_SETUP, recoveryDisk, useHugepages, driverSyncDisk, networkEnabled));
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
                    try {
                        vm = uart.createVm(avf);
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
                        avf.start(vm);
                    } catch (Exception firstFailure) {
                        if (!useHugepages) throw firstFailure;
                        Log.w(TAG, "Windows VM start failed with hugepages=true; retrying with hugepages=false", firstFailure);
                        if (vm != null) {
                            try { avf.stop(vm); } catch (Exception ignored) {}
                            vm = null;
                        }
                        if (avf != null) {
                            avf.close();
                            avf = null;
                        }
                        useHugepages = false;
                        avf = new WindowsAvfOwner(WindowsAvfOwner.rawConfig(context, wrapper, disk,
                                effectiveAvf.memoryBytes(), AvfLaunchProfile.MATCH_HOST.equals(effectiveAvf.topology()),
                                boot == Boot.READ_ONLY_SETUP, recoveryDisk, false, driverSyncDisk, networkEnabled));
                        vm = uart.createVm(avf);
                        try {
                            avf.observeDeath(vm, reason -> {
                                deathReason = reason;
                                Log.i(TAG, "Windows AVF death reason=" + reason);
                            });
                            observingDeath = true;
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                        avf.start(vm);
                    }
                    phase = Phase.BOOTING;
                }
                watchdog.scheduleWithFixedDelay(this::checkGuest, 1, 1, TimeUnit.SECONDS);
                if (boot == Boot.INSTALL) {
                    watchdog.scheduleWithFixedDelay(this::pollInstallerProgress, 2, 2, TimeUnit.SECONDS);
                } else if (boot == Boot.INSTALLED) {
                    watchdog.scheduleWithFixedDelay(this::pollDriverSyncReport, 6, 8, TimeUnit.SECONDS);
                }
                watchdog.schedule(this::checkBootDeadline,
                        postInstallStart ? 600_000 : WindowsKdUart.BOOT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                uart.serve(() -> {
                    synchronized (this) {
                        if (!stopRequested && error.isEmpty()) phase = Phase.WAITING_DISPLAY;
                    }
                }, AvfLaunchProfile.MATCH_HOST.equals(effectiveAvf.topology()), hostCpus);
                synchronized (this) {
                    if (!stopRequested && !exited && error.isEmpty()) throw new IOException("Windows Setup UART ended");
                }
            }
        } catch (Exception | LinkageError failure) {
            boolean unexpected;
            synchronized (this) {
                unexpected = !stopRequested && !exited && error.isEmpty();
                if (unexpected) error = rootMessage(failure);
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
            WindowsAvfOwner ownerToClose;
            synchronized (this) {
                ownerToClose = retainedAfterStopFailure == null ? avf : null;
                if (ownerToClose != null) avf = null;
            }
            if (ownerToClose != null) {
                ownerToClose.close();
            }
            if (recoveryStaging != null && retainedAfterStopFailure == null) {
                if (WindowsAvfOwner.isDebuggableQa(context)) saveRecoveryReport(recoveryStaging);
                try (var files = Files.walk(recoveryStaging)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
                } catch (IOException cleanup) {
                    Log.w(TAG, "Could not delete the temporary Windows recovery disk", cleanup);
                }
            }
            boolean installedVerified = false;
            if (boot == Boot.INSTALLED) {
                pollDriverSyncReport();
            }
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

    private File prepareDriverSyncDiskIfNeeded(WindowsWorkspaceConfig.Config cfg) {
        try {
            ComponentManager cm = ComponentManager.get(context);
            String ver = cfg.targetDriverVersion();
            File driverDir = null;
            if (ver != null && !ver.isEmpty()) {
                File candidate = cm.storage().versionDir(ComponentCatalog.ID_WINDOWS_DRIVERS, ver);
                if (candidate.isDirectory()) driverDir = candidate;
            }
            if (driverDir == null) {
                driverDir = cm.storage().activeDir(ComponentCatalog.ID_WINDOWS_DRIVERS);
            }
            if (ver == null || ver.isEmpty()) {
                ver = cm.storage().readActiveVersion(ComponentCatalog.ID_WINDOWS_DRIVERS);
            }
            WindowsDriverManifest.Manifest manifest = WindowsDriverManifest.buildFromDriverDirectory(
                    ver == null || ver.isEmpty() ? "31.0.179.6" : ver, driverDir);
            activeDriverManifest = manifest;
            if (boot != Boot.INSTALL && (boot != Boot.INSTALLED || (!cfg.needsDriverSync() && manifest.isComplete()))) {
                return null;
            }
            File syncImg = new File(context.getFilesDir(), "windows-driver-sync.img");
            WindowsDriverSyncImage.build(syncImg, cfg, manifest, driverDir);
            Log.i(TAG, "Built read-only driver-sync.img (" + syncImg.length()
                    + " bytes, driverPack=" + manifest.packVersion()
                    + ", completeness=" + manifest.completeness()
                    + ", missingFiles=" + manifest.missingFiles().size()
                    + ", modules=" + manifest.modules().size()
                    + ", gpuAccel=" + cfg.gpuAccelEnabled()
                    + ", audio=" + cfg.audioEnabled()
                    + ", net=" + cfg.networkEnabled()
                    + ", expand=" + cfg.pendingDiskExpand() + ")");
            return syncImg;
        } catch (Exception e) {
            Log.w(TAG, "Could not build driver-sync.img; continuing without sync volume", e);
            return null;
        }
    }

    private void pollInstallerProgress() {
        try {
            int floor = liveProgress != null ? liveProgress.overallPercent() : 22;
            WindowsInstallerProgress.Snapshot snap = WindowsSetupDisk.readLiveProgress(
                    WindowsSetupDisk.workspace(context), floor);
            if (snap != null) {
                liveProgress = snap;
                OpenAvfHost host = OpenAvfHost.active();
                if (host != null) host.onJavaStateChanged();
            }
        } catch (RuntimeException ignored) {}
    }

    private void pollDriverSyncReport() {
        try {
            String report = WindowsSetupDisk.readSyncReport(WindowsSetupDisk.workspace(context));
            if (report == null || report.isBlank()) return;
            WindowsWorkspaceConfig.Config cur = WindowsWorkspaceConfig.load(context.getFilesDir());
            WindowsWorkspaceConfig.Config updated = WindowsDriverManifest.applyGuestReport(cur, report);
            if (updated != cur) {
                WindowsWorkspaceConfig.save(context.getFilesDir(), updated);
                Log.i(TAG, "Updated Windows workspace sync state from guest report: driver="
                        + updated.appliedDriverVersion() + " gpu=" + updated.appliedGpuAccelEnabled());
                OpenAvfHost host = OpenAvfHost.active();
                if (host != null) host.onJavaStateChanged();
            }
        } catch (Exception ignored) {}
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

    synchronized Object vm() { return vm; }
    synchronized boolean installedBoot() { return boot == Boot.INSTALLED; }
    synchronized boolean acceptsQaConnections() { return boot == Boot.INSTALLED && vm != null && !stopRequested && !exited; }
    private synchronized boolean recoveryBoot() { return boot == Boot.RECOVERY; }

    /** Adapter for the existing H.264 receiver's app-owned AVF connection. */
    public ParcelFileDescriptor connectVsock(long port) throws IOException, ReflectiveOperationException {
        Object current;
        synchronized (this) {
            boolean displayActive = phase == Phase.WAITING_DISPLAY || phase == Phase.DISPLAYING;
            boolean qaMaintenance = port == 4056 && phase == Phase.DISPLAY_UNAVAILABLE
                    && WindowsAvfOwner.isDebuggableQa(context);
            if ((port != 4055 && port != 4056 && port != 4057) || (!displayActive && !qaMaintenance) || vm == null) {
                throw new IOException("Windows Setup display socket is unavailable");
            }
            current = vm;
        }
        return avf.connectVsock(current, (int) port);
    }

    private File verifiedWrapper(File directory) throws Exception {
        byte[] bytes;
        try (var input = com.example.winavf.components.ComponentAssetStore.open(context, WRAPPER)) {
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
