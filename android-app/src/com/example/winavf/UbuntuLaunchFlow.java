// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;
import com.example.winavf.UbuntuLiveSessionMedia.Profile;
import com.example.winavf.UbuntuWorkspaceMedia.Installer;
import com.example.winavf.UbuntuWorkspaceMedia.Request;
import com.example.winavf.runtime.RuntimeTransition;
import com.example.winavf.runtime.VmLifecycle;
import com.example.winavf.workspace.DisplaySettings;
import com.example.winavf.workspace.DisplaySettings.Mode;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Prepares and boots installed and temporary Ubuntu sessions with the shared AVF configuration. */
final class UbuntuLaunchFlow {
    private static final boolean LOCAL_DISK_INSPECTION = false;
    interface Host {
        boolean running();
        boolean mayBeRunning();
        void reconnect();
        void beginBoot();
        void resetFrame();
        void showBootStatus(String message);
        void updateBootText(String message);
        void showLiveFailure();
        void bootCancelled();
        void showHandoffFailure(String message);
        Object launch(Object configuration, String consoleLog) throws Exception;
        void attachDisplay(Object vm);
        void requestRepair();
        void show(String message);
    }

    private final Activity activity;
    private final SharedPreferences preferences;
    private final VmLifecycle lifecycle;
    private final RuntimeTransition transition;
    private final UbuntuWorkspaceBoot workspace;
    private final UbuntuLiveSessionMedia live;
    private final DisplayConnection displayConnection;
    private final Host host;
    private final DisplaySettings displaySettings;
    private volatile int guestRevision;
    private volatile long launchStartedElapsed;
    private volatile String launchSession = "none";
    private volatile GraphicsProfile.Effective graphics;

    UbuntuLaunchFlow(Activity activity, VmLifecycle lifecycle, RuntimeTransition transition,
                     UbuntuWorkspaceStorage storage, GuestMediaFiles files, DisplayConnection displayConnection, Host host) {
        this.activity = activity;
        this.preferences = activity.getPreferences(0);
        this.lifecycle = lifecycle;
        this.transition = transition;
        this.workspace = new UbuntuWorkspaceBoot(activity, preferences, storage, files);
        this.live = new UbuntuLiveSessionMedia(activity, preferences, files);
        this.displayConnection = displayConnection;
        this.host = host;
        this.displaySettings = new DisplaySettings(preferences);
    }

    void resumeOrRepair() {
        try { GraphicsProfile.requireInstalledSupport(workspaceGraphics(false)); }
        catch (IllegalArgumentException | IllegalStateException error) {
            host.show(error.getMessage());
            return;
        }
        if (host.running() || !lifecycle.beginStorageMutation()) {
            host.show("Stop the active VM before inspecting the installed Ubuntu workspace.");
            return;
        }
        boolean installed;
        try {
            installed = workspace.inspectInstalledForResume().candidateFound();
        } catch (Exception failure) {
            host.show("Could not verify the installed Ubuntu handoff: " + IoUtil.rootMessage(failure));
            return;
        } finally {
            lifecycle.endStorageMutation();
        }
        if (installed) {
            host.show("Found the completed Ubuntu boot handoff; starting the persistent installation.");
            startPersistent(Request.FIRST_BOOT, Installer.DEFAULT);
        } else {
            activity.runOnUiThread(host::requestRepair);
        }
    }

    void startPersistent(Request request, Installer installer) {
        if (VmRuntimeService.runningVm() != null) {
            host.reconnect();
            return;
        }
        if (host.running()) {
            host.show("Stop the running VM before opening the Ubuntu installer or installed system.");
            return;
        }
        if (!lifecycle.beginStart()) return;
        var plan = workspace.plan(request, installer);
        if (plan.installing()) lifecycle.install(VmLifecycle.Install.PREPARING);
        else if (plan.firstBoot()) lifecycle.install(VmLifecycle.Install.FIRST_BOOT);
        beginLaunchDiagnostics("PERSISTENT_UBUNTU");
        host.beginBoot();
        host.resetFrame();
        try {
            startPreparedWorkspace(plan);
        } catch (Exception failure) {
            if (finishCancelledBoot()) return;
            // A callback may already have moved the lifecycle to ERROR; retain the thrown cause.
            if (plan.installing() || plan.firstBoot()) lifecycle.install(VmLifecycle.Install.FAILED);
            failBoot("Ubuntu could not start: ", failure);
        }
    }

    private void startPreparedWorkspace(UbuntuWorkspaceBoot.Plan plan) throws Exception {
        var mode = workspaceGraphics(plan.request() == Request.CREATE);
        GraphicsProfile.requireInstalledSupport(mode);
        requireLaunchPermissions();
        var prepared = workspace.prepare(plan, host.running());
        launchDiagnostic("MEDIA_PREPARED", "installed=" + prepared.installed() + ",handoff=" + prepared.handoff());
        if (mode == GraphicsProfile.Mode.BASELINE) {
            mode = prepared.mavk() ? GraphicsProfile.Mode.MAVK : GraphicsProfile.Mode.PLATFORM_2D;
        }
        int refreshHz = requestedRefreshHz();
        var media = prepared.media();
        Object configuration = configuration(media.kernel(), media.disk(), false, true, prepared.mavk(), refreshHz,
                false, mode, true);
        recordDisplayBoot(prepared.installed(), false, true, prepared.mavk(), refreshHz);
        if (prepared.handoff()) workspace.markHandoffPending();
        guestRevision = 0;
        launchDiagnostic("VM_RUN_BEGIN", "profile=" + (prepared.mavk() ? "MAVK" : "PERSISTENT"));
        Object vm;
        try {
            vm = host.launch(configuration, "ubuntu-persistent-serial.log");
        } catch (Exception firstFailure) {
            if (firstFailure instanceof java.util.concurrent.CancellationException) throw firstFailure;
            android.util.Log.w("UAVF-AVF", "Ubuntu launch failed with hugepages=true; retrying with hugepages=false", firstFailure);
            Object fallbackConfig = configuration(media.kernel(), media.disk(), false, true, prepared.mavk(), refreshHz,
                    false, mode, false);
            vm = host.launch(fallbackConfig, "ubuntu-persistent-serial.log");
        }
        launchDiagnostic("VM_RUN_RETURNED", "durationMs=" + elapsedLaunchMs());
        if (lifecycle.state() == VmLifecycle.State.ERROR || lifecycle.state() == VmLifecycle.State.STOPPED) {
            launchDiagnostic("VM_RUN_NOT_ACTIVE", "lifecycle=" + lifecycle.state());
            return;
        }
        scheduleGuestGraphics(vm);
        if (graphics.display()) host.attachDisplay(vm);
        if (graphics.display()) probe(vm, prepared.installed());
        workspace.recordLaunch(plan, prepared);
        launchDiagnostic(graphics.display() ? "DISPLAY_ATTACH_REQUESTED" : "HEADLESS_NO_DESKTOP_ATTACH",
                "transport=" + graphics.transport());
        boolean guestStartsInstaller = prepared.handoff()
                && media.firstBootInstaller() == UbuntuWorkspaceMedia.Installer.COMPATIBILITY;
        if (prepared.handoff() && graphics.display() && !guestStartsInstaller) scheduleInstaller(vm);
        if (guestStartsInstaller) appendReport("INSTALLER_AUTOSTART=GUEST_GRAPHICAL_SESSION");
        host.showBootStatus(prepared.handoff() ? "Starting Ubuntu Setup…" : "Starting installed Ubuntu…");
        host.show(prepared.handoff()
                ? "Starting Ubuntu Setup…"
                : "Starting the installed Ubuntu system.");
    }

    private GraphicsProfile.Mode workspaceGraphics(boolean creating) {
        var requested = GraphicsProfile.requested(preferences);
        if (requested == GraphicsProfile.Mode.SOFTWARE_X11
                && (creating || UbuntuWorkspaceMedia.usesCompatibilityPlatform(preferences))) {
            // The installer and authenticated GDM session have their own renderer selection.
            return GraphicsProfile.Mode.BASELINE;
        }
        return requested;
    }

    void startLive(Profile profile, boolean useProductDefaults) {
        startLive(profile, useProductDefaults, false);
    }

    void startLive(Profile profile, boolean useProductDefaults, boolean mavkExperiment) {
        if (host.running() || !lifecycle.beginStart()) {
            host.show("The workspace is already starting, running or stopping.");
            return;
        }
        beginLaunchDiagnostics("UBUNTU_LIVE_" + profile.name());
        host.beginBoot();
        host.resetFrame();
        host.showBootStatus("Preparing Ubuntu live session…");
        try {
            startPreparedLive(profile, useProductDefaults, mavkExperiment);
        } catch (Exception failure) {
            if (finishCancelledBoot()) return;
            // Preserve diagnostics even when an AVF callback has already reported ERROR.
            String reason = setBootFailure(failure);
            activity.runOnUiThread(host::showLiveFailure);
            host.show("Ubuntu Live could not start: " + reason);
        }
    }

    private void startPreparedLive(Profile profile, boolean useProductDefaults, boolean mavkExperiment) throws Exception {
        if (host.mayBeRunning()) throw new IllegalStateException("Stop the VM before preparing Live media");
        requireLaunchPermissions();
        boolean skipDigest = preferences.getBoolean("skip_disk_validation", false);
        if (skipDigest) host.show("Disk verification skipped for official Ubuntu ISO.");
        boolean inspectInstalled = requestsLocalDiskInspection(activity.getIntent());
        var prepared = live.prepare(profile, useProductDefaults, displaySettings, skipDigest, inspectInstalled, mavkExperiment);
        launchDiagnostic("MEDIA_PREPARED", "profile=" + profile.name()
                + ",bootMedia=" + prepared.layout().name());
        int refreshHz = requestedRefreshHz();
        boolean mavk = prepared.mavk() != null;
        var mode = mavkExperiment ? GraphicsProfile.Mode.MAVK
                : prepared.layout() == com.example.winavf.storage.UbuntuLiveMedia.Profile.SOFTWARE_X11
                ? GraphicsProfile.Mode.SOFTWARE_X11 : GraphicsProfile.requested(preferences);
        Object configuration = configuration(prepared.kernel(), prepared.disk(),
                profile.disableUdmabuf, profile.hostVirgl, mavk, refreshHz, true, mode, true);
        prepared.invalidateReadyMarker();
        recordDisplayBoot(false, true, profile.supportsEncodedDisplay(), mavk, refreshHz);
        launchDiagnostic("VM_RUN_BEGIN", "profile=" + profile.name() + ",mavk=" + mavk);
        Object vm;
        try {
            vm = host.launch(configuration, "frame-bridge-test-serial.log");
        } catch (Exception firstFailure) {
            if (firstFailure instanceof java.util.concurrent.CancellationException) throw firstFailure;
            android.util.Log.w("UAVF-AVF", "Ubuntu Live launch failed with hugepages=true; retrying with hugepages=false", firstFailure);
            Object fallbackConfig = configuration(prepared.kernel(), prepared.disk(),
                    profile.disableUdmabuf, profile.hostVirgl, mavk, refreshHz, true, mode, false);
            vm = host.launch(fallbackConfig, "frame-bridge-test-serial.log");
        }
        launchDiagnostic("VM_RUN_RETURNED", "durationMs=" + elapsedLaunchMs());
        if (lifecycle.state() == VmLifecycle.State.ERROR || lifecycle.state() == VmLifecycle.State.STOPPED) {
            launchDiagnostic("VM_RUN_NOT_ACTIVE", "lifecycle=" + lifecycle.state());
            return;
        }
        scheduleGuestGraphics(vm);
        if (graphics.display()) host.attachDisplay(vm);
        if (graphics.display()) probe(vm, false);
        live.recordBoot(profile, prepared);
        launchDiagnostic(graphics.display() ? "DISPLAY_ATTACH_REQUESTED" : "HEADLESS_NO_DESKTOP_ATTACH",
                "transport=" + graphics.transport());
        host.show(graphics.display() ? "Ubuntu Live started; waiting for the guest display."
                : "Ubuntu Live started in headless mode; no desktop display requested.");
    }

    private Object configuration(File kernel, File disk, boolean disableUdmabuf,
                                  boolean hostVirgl, boolean mavk, int refreshHz, boolean temporary,
                                  GraphicsProfile.Mode mode, boolean useHugepages) throws Exception {
        graphics = GraphicsProfile.resolve(preferences, activity.getIntent(), hostVirgl, mavk, mode);
        int requestedRam = preferences.getInt("linux_ram_gib", 4);
        // Live runs share Android's memory with the ISO filesystem cache.
        String ramPreference = temporary ? "ubuntu_live_ram_gib" : "linux_ram_gib";
        int effectiveRam = temporary ? preferences.getInt(ramPreference, 4) : requestedRam;
        int liveMiB = temporary ? preferences.getInt("ubuntu_live_ram_mib", 0) : 0;
        if (liveMiB != 0) effectiveRam = liveMiB / 1024;
        var verifiedProfile = liveMiB != 0 || preferences.contains(ramPreference) ? null : AvfLaunchProfile.current(activity);
        if (verifiedProfile != null && verifiedProfile.memoryBytes() % (1L << 30) == 0) {
            effectiveRam = (int) Math.min(effectiveRam, verifiedProfile.memoryBytes() >> 30);
        }
        var resources = new WorkspaceConfig(effectiveRam,
                preferences.getBoolean(temporary ? "ubuntu_live_one_cpu" : "linux_one_cpu", false),
                displaySettings.resolution(Mode.FALLBACK));
        var viewport = resources;
        if ("mavk".equals(graphics.transport()) || graphics.display()
                && !"raw-rfb".equals(graphics.transport())
                && displaySettings.encodedEnabled() && displaySettings.hasResolution(Mode.H264)) {
            viewport = new WorkspaceConfig(resources.ramGiB, resources.oneCpu,
                    displaySettings.resolution(mavk ? Mode.MAVK : Mode.H264));
        }
        File inspectionDisk = temporary ? installedDiskForLocalInspection(disk) : null;
        boolean repairDisk = inspectionDisk != null && !requestsWindowsDisplayInspection(activity.getIntent())
                && requestsLocalDiskRepair(activity.getIntent());
        var media = new UbuntuVmConfig.Media(kernel, disk, null, inspectionDisk, repairDisk);
        boolean software2d = UbuntuVmConfig.software2d(preferences, hostVirgl, mavk);
        long memoryBytes = liveMiB == 0 ? resources.memoryBytes() : WorkspaceConfig.liveMemoryBytes(liveMiB);
        String cpuTopology = AvfConfigAdapter.ubuntuTopology(activity, memoryBytes, resources.topology());
        var options = new UbuntuVmConfig.Options(AvfGuest.UBUNTU_VM, memoryBytes, cpuTopology,
                viewport.width, viewport.height, refreshHz, disableUdmabuf, hostVirgl, software2d, mavk, mode);
        String gpuProfile = UbuntuVmConfig.describeGpu(preferences, activity.getIntent(), options);
        appendReport("EFFECTIVE_LAUNCH_CONFIG session=" + launchSession + " " + gpuProfile
                + ",ramBytes=" + memoryBytes + ",cpu=" + cpuTopology
                + ",display=" + (graphics.display() ? viewport.resolution() : "none") + ",refreshHz=" + refreshHz);
        launchDiagnostic("CONFIG_BUILD_BEGIN", gpuProfile);
        Object config = UbuntuVmConfig.build(activity, preferences, activity.getIntent(), media, options, useHugepages);
        if (inspectionDisk != null) launchDiagnostic("INSTALLED_DISK_ATTACHED", repairDisk ? "read-write test repair" : "read-only");
        launchDiagnostic("CONFIG_BUILT", "gpu=" + gpuProfile + ",ramBytes=" + memoryBytes
                + ",cpu=" + cpuTopology + ",display=" + viewport.resolution() + ",refreshHz=" + refreshHz);
        return config;
    }

    static final String INSPECT_INSTALLED_DISK = "inspect_installed_ubuntu_read_only";
    static final String INSPECT_WINDOWS_DISPLAY = "inspect_windows_display_read_only";
    static final String REPAIR_TEST_DISK = "repair_installed_ubuntu_test_disk";

    static boolean requestsLocalDiskInspection(android.content.Intent intent) {
        return LOCAL_DISK_INSPECTION && intent != null
                && (intent.getBooleanExtra(INSPECT_INSTALLED_DISK, false) || requestsLocalDiskRepair(intent)
                    || requestsWindowsDisplayInspection(intent));
    }

    static boolean requestsWindowsDisplayInspection(android.content.Intent intent) {
        return LOCAL_DISK_INSPECTION && intent != null && intent.getBooleanExtra(INSPECT_WINDOWS_DISPLAY, false);
    }

    static boolean requestsLocalDiskRepair(android.content.Intent intent) {
        return LOCAL_DISK_INSPECTION && intent != null && intent.getBooleanExtra(REPAIR_TEST_DISK, false);
    }

    private File installedDiskForLocalInspection(File liveDisk) throws IOException {
        if (!requestsLocalDiskInspection(activity.getIntent())) return null;
        boolean windows = requestsWindowsDisplayInspection(activity.getIntent());
        if (windows && VmRuntimeService.windowsSetupBusy()) {
            throw new IOException("Stop Windows before inspecting its display logs.");
        }
        File installed = windows ? WindowsSetupDisk.workspace(activity).toFile() : UbuntuWorkspaceStorage.disk(activity);
        if (!installed.isFile() || installed.getCanonicalFile().equals(liveDisk.getCanonicalFile())) {
            throw new IOException("A separate installed disk is required for inspection.");
        }
        return installed;
    }

    private void recordDisplayBoot(boolean installed, boolean temporary, boolean encoded, boolean mavk, int refreshHz) {
        // PLATFORM_2D disables the AVF VirGL device, but the installed guest's
        // software H.264 service is independent of that device.
        boolean acceptsEncoded = graphics.display() && encoded
                && (!"raw-rfb".equals(graphics.transport())
                    || ((installed || !UbuntuWorkspaceMedia.usesCompatibilityPlatform(preferences))
                        && graphics.mode() == GraphicsProfile.Mode.PLATFORM_2D));
        preferences.edit().putBoolean("linux_current_boot_installed", installed)
                .putBoolean("linux_current_boot_temporary", temporary)
                .putString("linux_current_boot_graphics_profile", graphics.mode().name())
                .putBoolean("linux_current_boot_encoded", acceptsEncoded)
                .putBoolean("linux_current_boot_mavk", "mavk".equals(graphics.transport()))
                .putInt(DisplaySettings.RUNNING_REFRESH_HZ, refreshHz)
                .putBoolean("linux_current_boot_receive_encoded", acceptsEncoded && displaySettings.encodedEnabled())
                .putString("linux_current_boot_h264_resolution", displaySettings.resolution(Mode.H264)).apply();
    }

    private int requestedRefreshHz() {
        int fallback = DisplaySettings.DEFAULT_REFRESH_HZ;
        var intent = activity.getIntent();
        return DisplaySettings.requireDiagnosticRefresh(intent == null ? fallback
                : intent.getIntExtra("encoded_guest_refresh_hz", fallback));
    }

    private void failBoot(String prefix, Exception failure) { host.show(prefix + setBootFailure(failure)); }

    private boolean finishCancelledBoot() {
        synchronized (lifecycle) {
            if (lifecycle.state() != VmLifecycle.State.STOPPING || lifecycle.owner() != null) return false;
            lifecycle.stopped(null, "Launch cancelled");
            lifecycle.install(VmLifecycle.Install.NONE);
        }
        activity.runOnUiThread(host::bootCancelled);
        return true;
    }

    private String setBootFailure(Exception failure) {
        String reason = IoUtil.rootMessage(failure);
        launchDiagnostic("LAUNCH_FAILED", reason);
        lifecycle.failStart(reason);
        transition.failure(reason, SystemClock.elapsedRealtime());
        return reason;
    }

    void probe(Object vm, boolean installed) {
        UbuntuReadinessProbe.start(vm, activity.getExternalFilesDir(null), installed,
                () -> !activity.isDestroyed() && lifecycle.owns(vm) && lifecycle.busy(),
                revision -> guestRevision = revision, this::markReady, host::show);
    }

    private void markReady() {
        preferences.edit().putBoolean(UbuntuWorkspaceMedia.INSTALLED_READY, true)
                .remove(DisplaySettings.FIRST_BOOT_MODE).apply();
        lifecycle.install(VmLifecycle.Install.READY);
    }

    private void scheduleInstaller(Object vm) {
        new UbuntuInstallerAutostart(displayConnection, () -> host.mayBeRunning() && lifecycle.owns(vm),
                () -> guestRevision, () -> lifecycle.install(VmLifecycle.Install.INSTALLING), this::appendReport,
                () -> activity.runOnUiThread(() -> host.updateBootText("Ubuntu Setup is opening full-screen…"))).start();
    }

    void finishHandoff() {
        try {
            var installed = workspace.inspectInstalled();
            appendReport(installed.evidence());
            if (!installed.candidateFound()) {
                failHandoff("No installed Ubuntu boot marker was found; the persistent disk was left untouched.");
                return;
            }
            long deadline = SystemClock.elapsedRealtime() + 15_000;
            while (host.running() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(300);
            workspace.clearHandoffPending();
            activity.runOnUiThread(() -> host.updateBootText("Starting installed Ubuntu for the first time…"));
            startPersistent(Request.FIRST_BOOT, Installer.DEFAULT);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            String reason = IoUtil.rootMessage(error);
            appendReport("POST_INSTALL_HANDOFF=FAILED " + reason);
            failHandoff("Could not start the installed Ubuntu handoff: " + reason);
        }
    }

    private void failHandoff(String message) {
        lifecycle.install(VmLifecycle.Install.FAILED);
        workspace.clearHandoffPending();
        activity.runOnUiThread(() -> host.showHandoffFailure(message));
    }

    private void appendReport(String message) {
        File report = new File(activity.getExternalFilesDir(null), "ubuntu-install-runtime-report.txt");
        try (var output = new FileOutputStream(report, true)) {
            output.write((message + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            Log.w("U-AVF", "Cannot append installer autostart report", error);
        }
    }

    /**
     * The CPU-only profile is selected inside the guest, after its control service is up.
     * The persistent GuestControl in UbuntuGuestServices owns that exchange and retries
     * it on every reconnect; the launch path only records the request. Waiting here used
     * to abort a valid Live boot: U-Boot, EDK2 and Linux userspace need far more than a
     * few seconds, and the failed exchange happened before the display was attached.
     */
    private void scheduleGuestGraphics(Object vm) {
        if (graphics.mode() != GraphicsProfile.Mode.SOFTWARE_X11) return;
        launchDiagnostic("GUEST_GRAPHICS_DEFERRED", graphics.descriptor());
    }

    private void requireLaunchPermissions() {
        for (String permission : java.util.List.of("android.permission.MANAGE_VIRTUAL_MACHINE",
                "android.permission.USE_CUSTOM_VIRTUAL_MACHINE")) {
            if (activity.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Missing AVF launch permission: " + permission);
        }
    }

    private void beginLaunchDiagnostics(String profile) {
        launchStartedElapsed = SystemClock.elapsedRealtime();
        launchSession = java.util.UUID.randomUUID().toString();
        File directory = activity.getExternalFilesDir(null);
        if (directory == null) directory = activity.getFilesDir();
        File report = new File(directory, "ubuntu-vm-launch-diagnostics.txt");
        try (var output = new FileOutputStream(report, false)) {
            output.write(("START session=" + launchSession + " profile=" + profile + " elapsedRealtimeMs=" + launchStartedElapsed + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            Log.w("UAVF-launch", "Could not start Ubuntu launch diagnostics", error);
        }
        Log.i("UAVF-launch", "START profile=" + profile);
    }

    private long elapsedLaunchMs() {
        return launchStartedElapsed == 0 ? -1 : Math.max(0, SystemClock.elapsedRealtime() - launchStartedElapsed);
    }

    private void launchDiagnostic(String stage, String detail) {
        long now = SystemClock.elapsedRealtime();
        String line = "session=" + launchSession + " elapsedRealtimeMs=" + now + " durationMs=" + elapsedLaunchMs()
                + " stage=" + stage + " detail=" + detail.replace('\n', ' ').replace('\r', ' ') + "\n";
        Log.i("UAVF-launch", line.trim());
        File directory = activity.getExternalFilesDir(null);
        if (directory == null) directory = activity.getFilesDir();
        try (var output = new FileOutputStream(new File(directory, "ubuntu-vm-launch-diagnostics.txt"), true)) {
            output.write(line.getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            Log.w("UAVF-launch", "Could not append Ubuntu launch diagnostics", error);
        }
    }
}
