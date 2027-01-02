// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.ui.ProductDialog;
import com.example.winavf.ui.UiLanguage;
import com.example.winavf.runtime.VmLifecycle;
import com.example.winavf.windows.WindowsIsoMetadata;
import com.example.winavf.windows.WindowsWorkspaceConfig;
import android.content.Intent;
import android.content.ActivityNotFoundException;

import android.app.Activity;
import android.net.Uri;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns document selection, disk preparation, and the Windows boot decision. */
final class WindowsSetupFlow {
    private static final boolean LOCAL_FIRMWARE_CONTROL = false;
    record Workspace(boolean isoAvailable, boolean setupAvailable, boolean isoSelected, boolean diskExists,
                     boolean diskReady, Progress progress) {
        boolean canChooseMedia(boolean vmRunning) {
            return isoAvailable && !diskExists && progress.phase() == null && !vmRunning;
        }

        String diskLabel() {
            if (diskReady) return IoUtil.formatBytes(WindowsSetupDisk.TARGET_BYTES);
            return diskExists ? "Настройка не завершена" : "Диск ещё не создан";
        }

        String status() {
            if (progress.phase() != null || setupAvailable) return progress.label(diskReady);
            return isoSelected ? "ISO проверен · Experimental" : "Экспериментальный запуск Windows";
        }

        String action(boolean chooseIso) {
            if (chooseIso) return "Выбрать ISO…";
            if (setupAvailable) return diskExists ? "Продолжить" : "Установка";
            return isoAvailable ? "Проверить ISO" : "Запустить";
        }
    }

    record Progress(WindowsSetupDisk.Phase phase, String error) {
        String label(boolean diskReady) {
            if (diskReady) return "Диск Windows сохранён";
            if (phase == null) {
                return error.isEmpty() ? "Экспериментальная установка Windows" : "Не удалось подготовить диск";
            }
            return switch (phase) {
                case CHECKING_ISO -> "Проверка Windows ISO…";
                case CHECKING -> "Проверка установочных файлов…";
                case COPYING -> "Подготовка загрузки Windows…";
                case FINALIZING -> "Проверка разметки диска…";
            };
        }
    }

    // The workspace screen reads process-wide progress after Activity recreation.
    private static volatile Progress progress = new Progress(null, "");
    private static volatile boolean resettingWorkspace;
    private static volatile Thread activePrepareThread;
    private static volatile boolean cancelPrepareRequested;
    private static volatile WindowsSetupRuntime.Boot preparedBoot;
    private static volatile WindowsIsoMetadata.IsoMetadata cachedIsoMetadata;
    private static volatile Uri cachedIsoUri;
    private static volatile boolean hybridInstallFlow;
    private final Activity activity;
    private final WindowsWorkspaceMedia media;
    private final BooleanSupplier screenActive;
    private final BooleanSupplier vmRunning;
    private final Runnable refresh;
    private final Runnable pickIso;
    private final Consumer<WindowsSetupRuntime.Boot> boot;
    private boolean inspectingDisk;

    WindowsSetupFlow(Activity activity, BooleanSupplier screenActive, BooleanSupplier vmRunning,
                     Runnable refresh, Runnable pickIso,
                     Consumer<WindowsSetupRuntime.Boot> boot) {
        this.activity = activity;
        this.media = new WindowsWorkspaceMedia(activity.getApplicationContext(), activity.getPreferences(0));
        this.screenActive = screenActive;
        this.vmRunning = vmRunning;
        this.refresh = refresh;
        this.pickIso = pickIso;
        this.boot = boot;
    }

    Progress progress() { return progress; }

    boolean checkingIso() {
        return progress.phase() == WindowsSetupDisk.Phase.CHECKING_ISO;
    }

    boolean preparing() {
        if (resettingWorkspace) return false;
        WindowsSetupDisk.Phase p = progress.phase();
        return p == WindowsSetupDisk.Phase.CHECKING
                || p == WindowsSetupDisk.Phase.COPYING
                || p == WindowsSetupDisk.Phase.FINALIZING;
    }

    boolean hybridFlowActive() {
        return hybridInstallFlow;
    }

    void clearHybridFlow() {
        hybridInstallFlow = false;
    }

    /** Cancels an active hybrid preparation immediately and reclaims `.windows-iso-*` staging. */
    void cancelHybridPreparation() {
        cancelPrepareRequested = true;
        hybridInstallFlow = false;
        Thread t = activePrepareThread;
        if (t != null) t.interrupt();
        progress = new Progress(null, "");
        notifyCompose();
        var app = activity.getApplicationContext();
        new Thread(() -> {
            try {
                if (t != null) {
                    try { t.join(3500L); } catch (InterruptedException ignored) {}
                }
                WindowsSetupDisk.removeInterruptedPreparation(app);
            } catch (IOException error) {
                Log.w("UAVF-Windows-Setup", "Cleanup after cancelled preparation failed", error);
            }
            notifyCompose();
        }, "U-AVF-windows-cancel-cleanup").start();
    }

    WindowsIsoMetadata.IsoMetadata isoMetadata() {
        Uri current = media.selectedIso();
        if (current == null) return null;
        if (cachedIsoMetadata != null && current.equals(cachedIsoUri)) {
            return cachedIsoMetadata;
        }
        return null;
    }

    String selectedIsoDisplayName() {
        Uri uri = media.selectedIso();
        return uri == null ? "" : media.displayName(uri);
    }

    void ensureIsoMetadataLoaded() {
        Uri current = media.selectedIso();
        if (current == null || checkingIso()) return;
        if (cachedIsoMetadata != null && current.equals(cachedIsoUri)) return;
        progress = new Progress(WindowsSetupDisk.Phase.CHECKING_ISO, "");
        notifyCompose();
        new Thread(() -> {
            try {
                WindowsIsoMetadata.IsoMetadata meta = media.readIsoMetadata(current);
                cachedIsoUri = current;
                cachedIsoMetadata = meta;
                progress = new Progress(null, "");
                Log.i("UAVF-Windows-ISO", "Parsed ISO metadata: " + meta.editions().size()
                        + " editions, langs=" + meta.allLanguages() + ", esd=" + meta.esd());
            } catch (IOException | RuntimeException | LinkageError e) {
                Log.w("UAVF-Windows-ISO", "Could not parse ISO metadata", e);
                progress = new Progress(null, IoUtil.rootMessage(e));
            }
            notifyCompose();
        }, "U-AVF-windows-iso-meta").start();
    }

    private static void notifyCompose() {
        OpenAvfHost host = OpenAvfHost.active();
        if (host != null) host.onJavaStateChanged();
    }

    boolean diskReady() {
        var disk = WindowsSetupDisk.workspace(activity).toFile();
        return disk.isFile() && WindowsSetupLayout.isSupportedDiskSize(disk.length());
    }

    boolean isoSelected() {
        return media.selectedIso() != null;
    }

    Workspace workspace() {
        // Capture progress before reading the disk so a concurrent publish
        // still causes a refresh even if this snapshot misses the new file.
        Progress current = progress;
        boolean isoAvailable = WindowsInstallIso.available();
        boolean diskExists = Files.exists(WindowsSetupDisk.workspace(activity), LinkOption.NOFOLLOW_LINKS);
        boolean setupAvailable = diskExists ? WindowsSetupDisk.available() : WindowsSetupDisk.isoSetupAvailable(activity);
        return new Workspace(isoAvailable, setupAvailable, isoAvailable && isoSelected(), diskExists,
                setupAvailable && diskReady(), current);
    }

    void open() {
        Progress current = progress;
        if (current.phase() != null) {
            notice(current.label(false));
            return;
        }
        if (launchPreparedIfReady()) return;
        Path workspace = WindowsSetupDisk.workspace(activity);
        if (Files.exists(workspace, LinkOption.NOFOLLOW_LINKS)) {
            inspectDisk(workspace);
        } else {
            chooseMedia(current.error());
        }
    }

    boolean handleFirmwareControl(Intent intent, VmLifecycle lifecycle) {
        if (!LOCAL_FIRMWARE_CONTROL || !intent.getBooleanExtra("apply_windows_test_firmware_control", false)) return false;
        intent.removeExtra("apply_windows_test_firmware_control");
        if (vmRunning.getAsBoolean() || VmLifecycle.compatibilityProbeActive() || progress.phase() != null
                || !lifecycle.beginStorageMutation()) {
            Log.w("UAVF-Windows-Setup", "Firmware control requires a stopped test workspace");
            return true;
        }
        progress = new Progress(WindowsSetupDisk.Phase.FINALIZING, "");
        new Thread(() -> {
            String failure = "";
            try {
                File source = new File(activity.getExternalFilesDir(null), "uavf-windows-r11-control.fd");
                Log.i("UAVF-Windows-Setup", WindowsSetupDisk.applyTestFirmwareControl(activity, source));
                Log.i("UAVF-Windows-Setup", "Firmware control readback="
                        + WindowsSetupDisk.firmwareEvidence(WindowsSetupDisk.workspace(activity)));
            } catch (IOException error) {
                failure = IoUtil.rootMessage(error);
                Log.w("UAVF-Windows-Setup", "Firmware control failed", error);
            } finally {
                lifecycle.endStorageMutation();
                progress = new Progress(null, failure);
                activity.runOnUiThread(refresh);
            }
        }, "U-AVF-windows-firmware-control").start();
        return true;
    }

    void confirmReset(boolean reinstall) {
        if (vmRunning.getAsBoolean() || VmLifecycle.compatibilityProbeActive() || progress.phase() != null) {
            notice("Сначала завершите текущий сеанс VM.");
            return;
        }
        ProductDialog.confirmRemoval(activity, reinstall ? "Начать заново" : "Удалить воркспейс",
                "Виртуальный диск Windows и все данные на нём будут удалены. Исходный ISO сохранится.",
                () -> reset(reinstall));
    }

    private void reset(boolean reinstall) {
        if (vmRunning.getAsBoolean() || VmLifecycle.compatibilityProbeActive() || progress.phase() != null) return;
        resettingWorkspace = true;
        progress = new Progress(WindowsSetupDisk.Phase.FINALIZING, "");
        notifyCompose();
        refresh.run();
        new Thread(() -> {
            String failure = "";
            long reclaimedBytes = 0L;
            try {
                VmRuntimeService.clearStoppedWindows();
                File root = activity.getFilesDir();
                long freeBefore = root.getUsableSpace();
                Path disk = WindowsSetupDisk.workspace(activity);
                if (Files.exists(disk, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isRegularFile(disk, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Unexpected Windows workspace path");
                }
                WindowsSetupDisk.removeInterruptedPreparation(activity);
                IoUtil.truncateAndDelete(disk);
                // The runtime directory holds the extracted wrapper, the UART helper
                // and the KD logs. It survived deletion and kept the space allocated.
                IoUtil.deleteTree(root, new File(root, "windows-setup-runtime"));
                IoUtil.deleteTree(root, new File(root, "payload"));
                WindowsSetupDisk.clearGeneratedTools(activity);
                IoUtil.truncateAndDelete(new File(root, "windows-driver-sync.img").toPath());
                WindowsWorkspaceConfig.file(root).delete();
                preparedBoot = null;
                hybridInstallFlow = false;
                if (!reinstall) {
                    media.forgetIso();
                    cachedIsoMetadata = null;
                    cachedIsoUri = null;
                    activity.getPreferences(0).edit().remove("windows_workspace_title")
                            .remove("last_display_windows").apply();
                }
                reclaimedBytes = Math.max(0L, root.getUsableSpace() - freeBefore);
                Log.i("UAVF-Windows-Setup", "Deleted Windows workspace; reclaimedBytes=" + reclaimedBytes);
            } catch (IOException error) {
                failure = IoUtil.rootMessage(error);
            }
            String result = failure;
            long freed = reclaimedBytes;
            resettingWorkspace = false;
            progress = new Progress(null, result);
            notifyCompose();
            activity.runOnUiThread(() -> {
                notifyCompose();
                OpenAvfHost host = OpenAvfHost.active();
                if (result.isEmpty() && !reinstall && host != null) {
                    String msg = freed >= (64L << 20)
                            ? String.format(java.util.Locale.US, "Воркспейс удалён · освобождено %.1f ГБ",
                                    freed / (double) (1L << 30))
                            : "Воркспейс удалён";
                    host.notifyUser(msg);
                }
                if (!screenActive.getAsBoolean()) return;
                refresh.run();
                if (!result.isEmpty()) notice(result);
                else if (reinstall) chooseMedia("");
            });
        }, "U-AVF-windows-reset").start();
    }

    private void chooseMedia(String failure) {
        Uri iso = media.selectedIso();
        boolean canPrepare = iso != null && WindowsSetupDisk.isoSetupAvailable(activity);
        String requirements = UiLanguage.text(
                "Поддерживаются: 26H2 en-US ARM64 (сейчас на сайте Microsoft) и 25H2 ru-RU ARM64 (26200.6584).")
                + "\n\n" + UiLanguage.format("Свободно %s · требуется %s",
                        IoUtil.formatBytes(activity.getFilesDir().getUsableSpace()),
                        IoUtil.formatBytes(WindowsSetupDisk.requiredFreeBytes()));
        if (!failure.isEmpty()) requirements += "\n\n" + failure;
        String select = iso == null ? "Выбрать ISO…" : "Заменить ISO…";
        if (!canPrepare) {
            ProductDialog.choose(activity, "Установка Windows ARM64", requirements,
                    new String[]{select, "Скачать ISO ↗"}, -1, choice -> {
                        if (choice == 0) pickIso.run();
                        else openOfficialDownload();
                    });
            return;
        }
        chooseSetupMode(requirements, true, () -> prepare(iso, WindowsSetupRuntime.Boot.INSTALL),
                () -> prepare(iso, WindowsSetupRuntime.Boot.PREVIEW),
                () -> prepare(iso, WindowsSetupRuntime.Boot.READ_ONLY_SETUP), pickIso);
    }

    private void openOfficialDownload() {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.microsoft.com/en-us/software-download/windows11arm64")));
        } catch (ActivityNotFoundException error) {
            notice("Не удалось открыть ссылку.");
        }
    }

    void selectIso(Uri source) {
        if (progress.phase() != null) {
            Log.w("UAVF-Windows-ISO", "Selection ignored while " + progress.phase() + " is active");
            notice("Подготовка Windows уже выполняется. Дождитесь завершения.");
            return;
        }
        progress = new Progress(WindowsSetupDisk.Phase.CHECKING_ISO, "");
        notifyCompose();
        if (screenActive.getAsBoolean()) refresh.run();
        new Thread(() -> inspectIso(source), "U-AVF-windows-iso").start();
    }

    private void inspectIso(Uri source) {
        long startedNs = System.nanoTime();
        try {
            var result = media.selectIso(source);
            WindowsIsoMetadata.IsoMetadata meta = null;
            try {
                meta = media.readIsoMetadata(source);
                cachedIsoUri = source;
                cachedIsoMetadata = meta;
            } catch (IOException | RuntimeException metaErr) {
                Log.w("UAVF-Windows-ISO", "Metadata XML parse warning", metaErr);
            }
            long elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L;
            if (elapsedMs < 550L) {
                try { Thread.sleep(550L - elapsedMs); } catch (InterruptedException ignored) {}
            }
            progress = new Progress(null, "");
            notifyCompose();
            Log.i("UAVF-Windows-ISO", "ARM64_EFI=PASS BOOT_WIM_BYTES=" + result.bootWimBytes()
                    + " INSTALL_IMAGE=" + (result.esd() ? "ESD" : "WIM") + " INSTALL_BYTES=" + result.installBytes()
                    + " EDITIONS=" + (meta == null ? 0 : meta.editions().size()));
            activity.runOnUiThread(() -> {
                notifyCompose();
                if (!screenActive.getAsBoolean()) return;
                refresh.run();
                if (WindowsSetupDisk.isoSetupAvailable(activity)) open();
                else notice("Образ содержит загрузчик ARM64 и файлы установки. Загрузка Setup из ISO пока недоступна.");
            });
        } catch (IOException | RuntimeException | LinkageError error) {
            String detail = IoUtil.rootMessage(error);
            progress = new Progress(null, detail);
            notifyCompose();
            Log.w("UAVF-Windows-ISO", "ISO check failed: " + error.getClass().getSimpleName() + ": " + detail, error);
            activity.runOnUiThread(() -> {
                notifyCompose();
                OpenAvfHost host = OpenAvfHost.active();
                if (host != null) host.notifyUser(detail);
                if (!screenActive.getAsBoolean()) return;
                refresh.run();
                notice(detail);
            });
        }
    }

    /**
     * One-click hybrid installer entry from the Compose Create screen:
     * saves {@link WindowsWorkspaceConfig}, prepares the sparse disk with customized
     * `INSTALL.CMD` + `OFFLINE.XML` (or resumes an already-prepared / interrupted disk
     * without re-splitting the 7+ GiB `install.wim`), and automatically launches WinPE (`Boot.INSTALL`).
     */
    void startHybridInstall(WindowsWorkspaceConfig.Config config) {
        Path existingDisk = WindowsSetupDisk.workspace(activity);
        boolean hasExistingDisk = Files.isRegularFile(existingDisk, LinkOption.NOFOLLOW_LINKS);
        Uri iso = media.selectedIso();
        if (iso == null && !hasExistingDisk) {
            OpenAvfHost host = OpenAvfHost.active();
            if (host != null) host.notifyUser("Выберите установочный ISO Windows 11 ARM64");
            return;
        }
        if (progress.phase() != null || vmRunning.getAsBoolean()) return;
        try {
            AvfCapabilities.windowsPreflight(activity).requireAvailable();
        } catch (ReflectiveOperationException error) {
            OpenAvfHost host = OpenAvfHost.active();
            String msg = "Windows AVF API unavailable: " + IoUtil.rootMessage(error);
            if (host != null) host.notifyUser(msg);
            else notice(msg);
            return;
        }
        try {
            WindowsWorkspaceConfig.save(activity.getFilesDir(), config);
            activity.getPreferences(0).edit()
                    .putString("windows_workspace_title", config.workspaceName())
                    .putInt("windows_refresh_hz", config.refreshHz())
                    .putInt("windows_ram_gib", config.ramGib())
                    .apply();
        } catch (IOException e) {
            OpenAvfHost host = OpenAvfHost.active();
            if (host != null) host.notifyUser(IoUtil.rootMessage(e));
            return;
        }
        cancelPrepareRequested = false;
        hybridInstallFlow = true;
        progress = new Progress(WindowsSetupDisk.Phase.CHECKING, "");
        notifyCompose();
        Thread worker = new Thread(() -> {
            try {
                if (hasExistingDisk && tryResumeExistingDisk(existingDisk, config)) {
                    progress = new Progress(null, "");
                    notifyCompose();
                    if (!cancelPrepareRequested) {
                        activity.runOnUiThread(() -> {
                            if (!cancelPrepareRequested && !vmRunning.getAsBoolean()) {
                                boot.accept(WindowsSetupRuntime.Boot.INSTALL);
                            }
                            notifyCompose();
                        });
                    }
                    return;
                }
                if (iso == null) {
                    throw new IOException("Выберите установочный ISO Windows 11 ARM64");
                }
                media.prepare(iso, config, phase -> {
                    if (!cancelPrepareRequested) {
                        progress = new Progress(phase, "");
                        notifyCompose();
                    }
                });
                if (cancelPrepareRequested) {
                    WindowsSetupDisk.removeInterruptedPreparation(activity);
                    progress = new Progress(null, "");
                    notifyCompose();
                    return;
                }
                progress = new Progress(null, "");
                notifyCompose();
                activity.runOnUiThread(() -> {
                    if (!cancelPrepareRequested && !vmRunning.getAsBoolean()) {
                        boot.accept(WindowsSetupRuntime.Boot.INSTALL);
                    }
                    notifyCompose();
                });
            } catch (java.io.InterruptedIOException cancelled) {
                Log.i("UAVF-Windows-Setup", "Hybrid preparation cancelled by user");
                hybridInstallFlow = false;
                progress = new Progress(null, "");
                notifyCompose();
            } catch (IOException | RuntimeException | LinkageError error) {
                if (cancelPrepareRequested) {
                    hybridInstallFlow = false;
                    progress = new Progress(null, "");
                } else {
                    Log.w("UAVF-Windows-Setup", "Hybrid preparation failed", error);
                    progress = new Progress(null, IoUtil.rootMessage(error));
                }
                notifyCompose();
            } finally {
                if (activePrepareThread == Thread.currentThread()) {
                    activePrepareThread = null;
                }
            }
        }, "U-AVF-windows-hybrid-prepare");
        activePrepareThread = worker;
        worker.start();
    }

    /**
     * Attempts to resume an interrupted Windows installation on an existing disk whose
     * Partition 1 (Setup ESP with WinPE + `sources/install*.swm`) is still intact.
     * Resets any half-written MSR/NTFS target partitions back to FRESH in milliseconds
     * and re-stages the updated `INSTALL.CMD` + `OFFLINE.XML`.
     */
    private boolean tryResumeExistingDisk(Path disk, WindowsWorkspaceConfig.Config config) throws IOException {
        if (!WindowsSetupDisk.available() || !WindowsSetupDisk.installToolsAvailable(activity)) {
            return false;
        }
        WindowsSetupLayout.Inspection layout = WindowsSetupLayout.inspect(disk);
        if (layout.state() == WindowsSetupLayout.State.NTFS_TARGET) {
            try {
                WindowsSetupDisk.verifyInstalledBcd(disk, layout);
                // Already installed and verified; caller should boot INSTALLED instead.
                throw new IOException("Windows уже установлена на этом виртуальном диске.");
            } catch (IOException unverified) {
                // Interrupted mid-install before BCD was written; safe to reset target partitions.
            }
        }
        // Verify Partition 1 WinPE + boot.wim integrity before touching GPT.
        var verified = WindowsSetupDisk.verifyBootFiles(activity, disk);
        if (!verified.guided()) return false;
        if (layout.state() != WindowsSetupLayout.State.FRESH) {
            Log.i("UAVF-Windows-Setup", "Resetting interrupted Windows target partitions ("
                    + layout.state() + ") back to FRESH for seamless resume");
            WindowsSetupLayout.resetToFresh(disk);
        }
        WindowsSetupDisk.writeGeneratedTools(activity, config);
        WindowsSetupDisk.verifyInstallTools(activity, disk, true);
        WindowsSetupDisk.verifyFreshGpt(disk);
        Log.i("UAVF-Windows-Setup", "Resuming Windows WinPE installation without re-splitting ISO");
        return true;
    }

    /** Resumes an interrupted hybrid installation using the persisted workspace config. */
    void resumeInterruptedHybridInstall() {
        WindowsWorkspaceConfig.Config cfg = WindowsWorkspaceConfig.load(activity.getFilesDir());
        startHybridInstall(cfg);
    }

    /** Safely expands an existing Windows sparse virtual disk when the VM is stopped. */
    void expandDisk(int newDiskSizeGib, Runnable onDone, Consumer<String> onError) {
        if (vmRunning.getAsBoolean() || progress.phase() != null) {
            onError.accept("Остановите Windows перед увеличением диска");
            return;
        }
        Path disk = WindowsSetupDisk.workspace(activity);
        if (!Files.isRegularFile(disk, LinkOption.NOFOLLOW_LINKS)) {
            onError.accept("Диск Windows не найден");
            return;
        }
        new Thread(() -> {
            try {
                WindowsSetupLayout.expandDisk(disk, newDiskSizeGib);
                WindowsWorkspaceConfig.Config cur = WindowsWorkspaceConfig.load(activity.getFilesDir());
                WindowsWorkspaceConfig.Config updated = cur.withDiskSize(newDiskSizeGib, true);
                WindowsWorkspaceConfig.save(activity.getFilesDir(), updated);
                Log.i("UAVF-Windows-Setup", "Expanded Windows sparse disk to " + newDiskSizeGib + " GiB (pending guest extend)");
                activity.runOnUiThread(() -> {
                    onDone.run();
                    notifyCompose();
                });
            } catch (IOException | RuntimeException e) {
                String msg = IoUtil.rootMessage(e);
                Log.w("UAVF-Windows-Setup", "Disk expansion failed", e);
                activity.runOnUiThread(() -> onError.accept(msg));
            }
        }, "U-AVF-windows-expand").start();
    }

    private void prepare(Uri iso, WindowsSetupRuntime.Boot selectedBoot) {
        if (iso == null || progress.phase() != null || vmRunning.getAsBoolean()) return;
        try {
            AvfCapabilities.windowsPreflight(activity).requireAvailable();
        } catch (ReflectiveOperationException error) {
            notice("Windows AVF API unavailable: " + IoUtil.rootMessage(error));
            return;
        }
        progress = new Progress(WindowsSetupDisk.Phase.CHECKING, "");
        refresh.run();
        startDiskPreparation(media, iso, selectedBoot);
    }

    private static void startDiskPreparation(WindowsWorkspaceMedia media, Uri iso, WindowsSetupRuntime.Boot selectedBoot) {
        // Only application-scoped storage survives on this worker. The visible
        // workspace observes progress and refreshes when the operation completes.
        new Thread(() -> {
            try {
                media.prepare(iso, phase -> progress = new Progress(phase, ""));
                preparedBoot = selectedBoot;
                progress = new Progress(null, "");
            } catch (IOException | RuntimeException | LinkageError error) {
                Log.w("UAVF-Windows-Setup", "Preparation failed", error);
                progress = new Progress(null, IoUtil.rootMessage(error));
            }
        }, "U-AVF-windows-prepare").start();
    }

    boolean launchPreparedIfReady() {
        if (!screenActive.getAsBoolean() || vmRunning.getAsBoolean() || progress.phase() != null) return false;
        WindowsSetupRuntime.Boot selectedBoot = preparedBoot;
        if (selectedBoot == null) return false;
        preparedBoot = null;
        boot.accept(selectedBoot);
        return true;
    }

    private void inspectDisk(Path disk) {
        if (inspectingDisk) return;
        inspectingDisk = true;
        new Thread(() -> {
            WindowsWorkspaceMedia.BootOptions options = null;
            try {
                options = media.inspect(disk);
            } catch (IOException | LinkageError error) {
                Log.w("UAVF-Windows-Setup", "Windows disk layout check failed", error);
            }
            var result = options;
            activity.runOnUiThread(() -> showBootOptions(result));
        }, "U-AVF-Windows-disk-layout").start();
    }

    private void showBootOptions(WindowsWorkspaceMedia.BootOptions options) {
        inspectingDisk = false;
        if (!screenActive.getAsBoolean() || vmRunning.getAsBoolean()) return;
        if (options == null) {
            ProductDialog.notice(activity, "Windows Setup",
                    "Не удалось проверить разметку диска Windows. Подробности доступны в журнале.");
            return;
        }
        switch (options) {
            case INSTALLED -> offerInstalledBoot();
            case PREVIEW_AND_INSTALL -> resumeInterruptedHybridInstall();
            case PREVIEW -> offerSetup(false);
            case PENDING_INSTALL, PARTITIONED -> ProductDialog.choosePrimary(
                    activity,
                    "Установка Windows прервана",
                    "Подготовленный установочный образ на диске сохранился. Можно сразу продолжить установку Windows без повторного разбора ISO или удалить диск и начать заново.",
                    new String[]{"Продолжить установку", "Начать заново"},
                    0,
                    false,
                    choice -> {
                        if (choice == 0) resumeInterruptedHybridInstall();
                        else confirmReset(true);
                    });
            case UNAVAILABLE -> ProductDialog.notice(activity, "Диск Windows подготовлен",
                    "Диск сохранён в U-AVF. Запуск Windows Setup с этого диска пока недоступен.");
        }
    }

    private void offerInstalledBoot() {
        String message = "Загрузчик установленной Windows проверен. При первом запуске продолжится настройка системы.";
        boolean debugBuild = (activity.getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        if (debugBuild && media.selectedIso() != null && WindowsSetupDisk.isoSetupAvailable(activity)) {
            ProductDialog.choose(activity, "Windows ARM64", message,
                    new String[]{"Запустить", "Открыть WinPE (тест)"}, 0, choice ->
                            boot.accept(choice == 0 ? WindowsSetupRuntime.Boot.INSTALLED : WindowsSetupRuntime.Boot.RECOVERY));
            return;
        }
        ProductDialog.show(activity, "Windows ARM64", message,
                "Запустить", false, () -> boot.accept(WindowsSetupRuntime.Boot.INSTALLED));
    }

    private void offerSetup(boolean guided) {
        long required = WindowsSetupDisk.requiredInstallFreeBytes();
        long available = activity.getFilesDir().getUsableSpace();
        boolean canInstall = guided && available >= required;
        String description = canInstall ? "" : guided
                ? UiLanguage.format("Для автоматической установки освободите ещё %d МиБ.",
                        (required - available + (1L << 20) - 1) >> 20)
                : UiLanguage.text("Автоматическая установка недоступна для этого диска.");
        chooseSetupMode(description, canInstall, () -> boot.accept(WindowsSetupRuntime.Boot.INSTALL),
                () -> boot.accept(WindowsSetupRuntime.Boot.PREVIEW),
                () -> boot.accept(WindowsSetupRuntime.Boot.READ_ONLY_SETUP), null);
    }

    private void chooseSetupMode(String description, boolean canInstall, Runnable automatic,
                                 Runnable manual, Runnable readOnly, Runnable replace) {
        var labels = new java.util.ArrayList<String>();
        var actions = new java.util.ArrayList<Runnable>();
        if (canInstall) {
            labels.add("Автоматическая установка");
            actions.add(() -> ProductDialog.show(activity, "Установить Windows",
                    "U-AVF создаст разделы на подготовленном виртуальном диске и начнёт установку Windows 11 Pro.",
                    "Установить", false, automatic));
        }
        labels.add("Свой сценарий установки");
        actions.add(() -> ProductDialog.show(activity, "Свой сценарий установки",
                "Выберите параметры установки в Windows Setup. Виртуальный диск доступен для записи.",
                "Открыть установщик", false, manual));
        labels.add("Открыть установщик без изменения ISO");
        actions.add(readOnly);
        if (replace != null) {
            labels.add("Заменить ISO…");
            actions.add(replace);
        }
        String note = UiLanguage.text("Исходный ISO сохраняется. В режиме просмотра виртуальный диск доступен только для чтения.");
        String message = description.isEmpty() ? note : description + "\n\n" + note;
        ProductDialog.choosePrimary(activity, "Установка Windows ARM64", message,
                labels.toArray(String[]::new), canInstall ? 0 : -1, false, index -> actions.get(index).run());
    }

    private void notice(String message) {
        ProductDialog.notice(activity, "Windows ARM64", message);
    }
}
