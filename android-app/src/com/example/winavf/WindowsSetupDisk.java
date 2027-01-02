// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.io.File;

import com.example.winavf.ui.UiLanguage;
import com.example.winavf.windows.WindowsInstallerProgress;
import com.example.winavf.windows.WindowsUnattendGenerator;
import com.example.winavf.windows.WindowsWorkspaceConfig;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

/** Builds a new Windows Setup disk in private storage from the selected ISO. */
final class WindowsSetupDisk {
    private static final long GIB = 1024L * 1024 * 1024;
    static final long MEDIA_BYTES = WindowsSetupLayout.MEDIA_BYTES;
    static final long TARGET_BYTES = WindowsSetupLayout.TARGET_BYTES;
    static final long RESERVE_BYTES = 5 * GIB;
    private static final long PREPARATION_HEADROOM = 64L * 1024 * 1024;
    // The retained installation consumed 9.77 GiB beyond its WinPE disk.
    private static final long INSTALL_HEADROOM = 10 * GIB;
    private static final int SECTOR = WindowsSetupLayout.SECTOR;
    private static final int ESP_OFFSET = 1024 * 1024;
    private static final long SOURCE_PARTITION_BYTES = MEDIA_BYTES - ESP_OFFSET - 33 * SECTOR;
    private static final long SPLIT_WIM_PART_BYTES = 3500L * 1024 * 1024;
    private static final long BOOT_STAGING_BYTES = 2 * GIB;
    /*
     * Space reservation for the extracted installation image. This is not a
     * compatibility gate: it only decides whether the device can hold the
     * split parts. It is sized for the largest retail install.wim observed so
     * far (26H2 en-US, 7.09 GiB) with room for a future release to grow.
     */
    private static final long INSTALL_WIM_RESERVE_BYTES = 8 * GIB;
    private static final String GENERATED_BOOT_HASH = "iso_boot_wim_sha256";
    private static final String BOOT_EFI_SHA = "893B7859B6E27598B8392F5EC9A9FB33C948FCAF4EF1918F28072ED5AB402E8B";
    private static final String NATIVE_DISPLAY_EFI_SHA = "688299BB5CA7DD8DE60D69EA03D3049D946CB57BE6CAA6F0BE3CFEA11E6B4957";
    private static final String SMP_DISPLAY_EFI_SHA = "359DED6E811F23B011566938B6F3CC8A01DF480D5E8225A320FEFE357CD98E3A";
    private static final String SMP_FDT_PCI_EFI_SHA = WindowsIsoBootRuntime.EFI_SHA;
    static final String SMP_FDT_WDDM_EFI_SHA = "9CF35CD89267CE3A6D318F8E491CB96E8B1D641554E249F6EBC8914F6F68F054";
    static final String SMP_FDT_WDDM_PPTT_EFI_SHA = "4238224C9604CB40C24CDCEF6C8ABFDA4814E1D5ECE800B6452249C2A42DD9FB";
    private static final String BOOT_WIM_SHA = "A90BA45CC1404CF18FE2F10CE195E565B8F70E45416583F2F25F3EF4391BEF15";
    private static final String[] INSTALL_TOOLS = {
            "INSTALL.CMD", "BASE.CMD", "BOOTPREP.CMD", "FIRSTBOT.CMD", "DISPLAY.CMD"
    };
    private static final int MAX_TOOL_BYTES = 16384;
    private static final int MAX_BROKER_BYTES = 71168;
    private record MediaProfile(String templateSha, String bootWimSha) {}

    private static MediaProfile guidedProfile(Context context) throws IOException {
        try (var input = com.example.winavf.components.ComponentAssetStore.open(context, "windows-setup/guided-profile.txt")) {
            String profile = new String(input.readNBytes(132), java.nio.charset.StandardCharsets.US_ASCII);
            if (!profile.matches("[0-9A-F]{64}\n[0-9A-F]{64}\n") || input.read() != -1
                    || profile.substring(65, 129).equals(BOOT_WIM_SHA))
                throw new IOException("Invalid packaged guided WinPE profile");
            return new MediaProfile(profile.substring(0, 64), profile.substring(65, 129));
        } catch (java.io.FileNotFoundException absent) {
            return null;
        }
    }

    private static final boolean AVAILABLE = load();

    private WindowsSetupDisk() {}

    enum Phase { CHECKING_ISO, CHECKING, COPYING, FINALIZING }

    static boolean available() { return AVAILABLE; }

    private static boolean load() {
        try {
            System.loadLibrary("uavf_windows_setup_fat");
            return true;
        } catch (UnsatisfiedLinkError absent) {
            return false;
        }
    }

    static long requiredFreeBytes() {
        return RESERVE_BYTES + MEDIA_BYTES + INSTALL_WIM_RESERVE_BYTES + BOOT_STAGING_BYTES + PREPARATION_HEADROOM;
    }
    static long requiredInstallFreeBytes() { return RESERVE_BYTES + INSTALL_HEADROOM; }

    /**
     * Rejects media that cannot produce a working installation.
     *
     * An ESD cannot be read by the splitter, so it is refused. The WIM size is
     * whatever the selected ISO contains: pinning one number would reject every
     * other release and language while adding no safety, because the split and
     * the install itself both read their length from this same measurement.
     */
    static void requireMatchingPayload(WindowsInstallIso.Inspection iso) throws IOException {
        if (iso.esd() || iso.installBytes() <= 0) {
            throw new IOException(UiLanguage.text(
                    "Нужен install.wim в формате WIM (не ESD) из ARM64-образа Windows."));
        }
    }

    static WindowsInstallIso.Inspection verifyInstallIso(ParcelFileDescriptor file) throws IOException {
        var inspection = WindowsInstallIso.inspect(file);
        requireMatchingPayload(inspection);
        return inspection;
    }

    static Path workspace(Context context) {
        WindowsKdBootProfile.setCacheDir(context.getNoBackupFilesDir());
        return context.getFilesDir().toPath().resolve("windows-25h2-setup.raw");
    }

    static synchronized void removeInterruptedPreparation(Context context) throws IOException {
        File root = context.getFilesDir();
        // A process exit during ISO preparation skips its finally block.
        try (var directories = Files.newDirectoryStream(root.toPath(), ".windows-iso-*")) {
            for (Path directory : directories) {
                if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    long freeBefore = root.getUsableSpace();
                    IoUtil.deleteTree(root, directory.toFile());
                    Log.i("UAVF-Windows-Setup", "Removed interrupted ISO preparation; free space delta="
                            + (root.getUsableSpace() - freeBefore));
                }
            }
        }
    }

    static boolean isoSetupAvailable(Context context) {
        return available() && WindowsInstallIso.available() && WindowsIsoBootRuntime.available(context)
                && installToolsAvailable(context);
    }

    static synchronized void prepare(Context context, ParcelFileDescriptor iso, Consumer<Phase> phase)
            throws IOException {
        prepare(context, iso, WindowsWorkspaceConfig.load(context.getFilesDir()), phase);
    }

    static synchronized void prepare(Context context, ParcelFileDescriptor iso,
                                     WindowsWorkspaceConfig.Config config, Consumer<Phase> phase)
            throws IOException {
        if (!isoSetupAvailable(context)) throw new IOException("The packaged Windows Setup runtime is unavailable.");
        phase.accept(Phase.CHECKING);
        Path root = context.getFilesDir().toPath().toRealPath();
        Path workspace = root.resolve(workspace(context).getFileName());
        if (Files.exists(workspace, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("A new private Windows workspace path is required.");
        removeInterruptedPreparation(context);
        verifyInstallIso(iso);
        if (root.toFile().getUsableSpace() < requiredFreeBytes())
            throw new IOException("Not enough space to assemble Windows Setup and preserve the device reserve.");

        // Persist customized INSTALL.CMD and OFFLINE.XML for this workspace so both staging and
        // subsequent pre-boot verification audit the exact generated files.
        writeGeneratedTools(context, config);

        Path staging = Files.createTempDirectory(root, ".windows-iso-");
        try {
            checkNotCancelled();
            phase.accept(Phase.COPYING);
            Path boot = Files.createDirectory(staging.resolve("winpe"));
            var runtime = WindowsIsoBootRuntime.prepare(context, iso, boot);
            checkNotCancelled();
            Path candidate = staging.resolve("workspace.raw");
            Path parts = Files.createDirectory(staging.resolve("parts"));
            buildIsoSource(context, iso, candidate, parts, config.diskSizeGib());
            // Immediately reclaim ~7.1 GiB of temporary SWM parts before staging boot runtime.
            IoUtil.deleteTree(staging.toFile(), parts.toFile());
            checkNotCancelled();
            phase.accept(Phase.FINALIZING);
            stageBootRuntime(candidate, runtime);
            verifyInstallTools(context, candidate, true);
            verifyFreshGpt(candidate);

            String[] hashes;
            try (var disk = ParcelFileDescriptor.open(candidate.toFile(), ParcelFileDescriptor.MODE_READ_ONLY)) {
                hashes = auditBootFiles(disk, ESP_OFFSET, SOURCE_PARTITION_BYTES);
            }
            String expectedWim;
            try (var streamed = Files.newInputStream(runtime.wim())) {
                expectedWim = sha(streamed);
            }
            if (!WindowsIsoBootRuntime.EFI_SHA.equals(hashes[0]) || !expectedWim.equals(hashes[1]))
                throw new IOException("Generated Windows Setup boot files failed readback.");
            if (root.toFile().getUsableSpace() < RESERVE_BYTES)
                throw new IOException("The storage reserve changed during Windows preparation.");
            checkNotCancelled();

            var provenance = context.getSharedPreferences("windows_setup_provenance", Context.MODE_PRIVATE);
            if (!provenance.edit().putString(GENERATED_BOOT_HASH, hashes[1]).commit())
                throw new IOException("Could not record the verified Windows boot image.");
            publish(candidate, workspace);
        } finally {
            try (var paths = Files.walk(staging)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException cleanup) {
                Log.w("UAVF-Windows-Setup", "Could not clear ISO staging", cleanup);
            }
        }
    }

    private static void checkNotCancelled() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("Windows preparation cancelled");
        }
    }

    private static File generatedToolsDir(Context context) {
        return new File(context.getFilesDir(), "windows-setup-generated");
    }

    static void writeGeneratedTools(Context context, WindowsWorkspaceConfig.Config config) throws IOException {
        File dir = generatedToolsDir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create generated Windows tool directory");
        }
        byte[] installCmd = WindowsUnattendGenerator.generateInstallCmd(config).getBytes(StandardCharsets.UTF_8);
        byte[] offlineXml = WindowsUnattendGenerator.generateOfflineUnattendXml(config).getBytes(StandardCharsets.UTF_8);
        if (installCmd.length > MAX_TOOL_BYTES || offlineXml.length > MAX_TOOL_BYTES) {
            throw new IOException("Generated Windows installation scripts exceed FAT tool limit");
        }
        Files.write(new File(dir, "INSTALL.CMD").toPath(), installCmd);
        Files.write(new File(dir, "OFFLINE.XML").toPath(), offlineXml);
    }

    static void clearGeneratedTools(Context context) {
        File dir = generatedToolsDir(context);
        if (dir.isDirectory()) {
            try {
                IoUtil.deleteTree(context.getFilesDir(), dir);
            } catch (IOException ignored) {}
        }
    }

    /** Estimates live bytes written inside `.windows-iso-*` staging directory during COPYING. */
    static long stagingBytesWritten(Context context) {
        long total = 0L;
        File root = context.getFilesDir();
        try (var dirs = Files.newDirectoryStream(root.toPath(), ".windows-iso-*")) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                Path parts = dir.resolve("parts");
                if (Files.isDirectory(parts)) {
                    try (var files = Files.list(parts)) {
                        for (Path p : files.toList()) {
                            try { total += Files.size(p); } catch (IOException ignored) {}
                        }
                    }
                }
                Path cand = dir.resolve("workspace.raw");
                if (Files.isRegularFile(cand)) {
                    try {
                        total += android.system.Os.stat(cand.toString()).st_blocks * 512L;
                    } catch (Throwable ignored) {}
                }
            }
        } catch (IOException ignored) {}
        return total;
    }

    /** Reads live WinPE `S:\UAVF\PROGRESS.LOG` and `S:\UAVF\CONSOLE.LOG` from the setup ESP. */
    static WindowsInstallerProgress.Snapshot readLiveProgress(Path disk, int floorPercent) {
        try (var volume = Fat32Volume.open(disk.toFile())) {
            String prog = "";
            String cons = "";
            if (volume.exists("UAVF", "PROGRESS.LOG")) {
                byte[] pBytes = volume.readFile(64 * 1024L, "UAVF", "PROGRESS.LOG");
                if (pBytes != null) prog = new String(pBytes, StandardCharsets.UTF_8);
            }
            if (volume.exists("UAVF", "CONSOLE.LOG")) {
                byte[] cBytes = volume.readFile(256 * 1024L, "UAVF", "CONSOLE.LOG");
                if (cBytes != null) cons = new String(cBytes, StandardCharsets.UTF_8);
            }
            return WindowsInstallerProgress.parse(prog, cons, floorPercent);
        } catch (IOException ignored) {
            return null;
        }
    }

    /** Reads `S:\UAVF\SYNC-REPORT.JSON` written by `openavf-driver-sync.ps1` inside Windows. */
    static String readSyncReport(Path disk) {
        try (var volume = Fat32Volume.open(disk.toFile())) {
            if (!volume.exists("UAVF", "SYNC-REPORT.JSON")) return "";
            byte[] data = volume.readFile(64 * 1024L, "UAVF", "SYNC-REPORT.JSON");
            return data == null ? "" : new String(data, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    static Path prepareRecovery(Context context, ParcelFileDescriptor iso, Path staging) throws IOException {
        long volumeBytes = WindowsSetupLayout.RECOVERY_BYTES - ESP_OFFSET - 33 * SECTOR;
        if (staging.toFile().getUsableSpace() < RESERVE_BYTES + BOOT_STAGING_BYTES * 2) {
            throw new IOException("Not enough space for the temporary Windows recovery disk.");
        }
        var boot = WindowsIsoBootRuntime.prepareRecovery(context, iso, Files.createDirectory(staging.resolve("boot")));
        Path repair = staging.resolve("RECOVER.CMD");
        try (var input = com.example.winavf.components.ComponentAssetStore.open(context, "windows-setup/RECOVER.CMD")) {
            Files.copy(input, repair);
        }
        Path disk = staging.resolve("recovery.raw");
        WindowsSetupLayout.createRecovery(disk);
        try (var output = ParcelFileDescriptor.open(disk.toFile(), ParcelFileDescriptor.MODE_READ_WRITE);
             var command = ParcelFileDescriptor.open(repair.toFile(), ParcelFileDescriptor.MODE_READ_ONLY)) {
            int result = createRecoverySource(iso.getFd(), output.getFd(), ESP_OFFSET, volumeBytes, command.getFd());
            if (result != 0) throw new IOException("Could not create the Windows recovery volume (" + result + ").");
        }
        stageBootRuntime(disk, boot, volumeBytes);
        try (var output = ParcelFileDescriptor.open(disk.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
             var wim = Files.newInputStream(boot.wim())) {
            MessageDigest efiDigest = digest(), wimDigest = digest();
            int result = auditRecoveryFat(output.getFd(), ESP_OFFSET, volumeBytes, efiDigest, wimDigest);
            if (result != 0) throw new IOException("Windows recovery FAT audit failed (" + result + ").");
            var hex = HexFormat.of().withUpperCase();
            if (!WindowsIsoBootRuntime.EFI_SHA.equals(hex.formatHex(efiDigest.digest()))
                    || !sha(wim).equals(hex.formatHex(wimDigest.digest()))) {
                throw new IOException("Windows recovery boot files failed readback.");
            }
        }
        try (var volume = Fat32Volume.open(disk.toFile())) {
            if (volume.exists("UAVF-DISPLAY.TAG") || volume.exists("UAVF", "INSTALL.OK")
                    || !Arrays.equals(Files.readAllBytes(repair), volume.readFile(MAX_TOOL_BYTES, "RECOVER.CMD"))) {
                throw new IOException("The Windows recovery volume contains unexpected Setup files.");
            }
        }
        return disk;
    }

    private static void stageBootRuntime(Path candidate, WindowsIsoBootRuntime.FilesForBoot runtime)
            throws IOException {
        stageBootRuntime(candidate, runtime, SOURCE_PARTITION_BYTES);
    }

    private static void stageBootRuntime(Path candidate, WindowsIsoBootRuntime.FilesForBoot runtime, long volumeBytes)
            throws IOException {
        try (var disk = ParcelFileDescriptor.open(candidate.toFile(), ParcelFileDescriptor.MODE_READ_WRITE);
             var wim = ParcelFileDescriptor.open(runtime.wim().toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
             var loader = ParcelFileDescriptor.open(runtime.loader().toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
             var bcd = ParcelFileDescriptor.open(runtime.bcd().toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
             var firmware = ParcelFileDescriptor.open(runtime.firmware().toFile(), ParcelFileDescriptor.MODE_READ_ONLY)) {
            int status = stageIsoBootRuntime(disk.getFd(), ESP_OFFSET, volumeBytes,
                    wim.getFd(), loader.getFd(), bcd.getFd(), firmware.getFd());
            if (status != 0) throw new IOException("Could not stage the Windows boot runtime (" + status + ").");
        }
    }

    /** Checks an unpartitioned Setup target before it is admitted to first boot. */
    static boolean verifyFresh(Context context, Path disk) throws IOException {
        if (!available()) throw new IOException("The Windows Setup disk reader is unavailable.");
        verifyFreshGpt(disk);
        return verifyBootFiles(context, disk).guided();
    }

    record VerifiedBoot(boolean guided, boolean matchHostCpus) {}

    static String applyTestFirmwareControl(Context context, File control) throws IOException {
        Path workspace = workspace(context);
        verifyFreshGpt(workspace);
        if (!verifyBootFiles(context, workspace).guided()) throw new IOException("Expected the guided Setup test disk");
        File disk = workspace.toFile();
        if (!WindowsIsoBootRuntime.COMPAT_FIRMWARE_SHA.equals(firmwareEvidence(workspace))) {
            throw new IOException("Expected the shared firmware as the test-disk preimage");
        }
        long offset;
        long bytes = 2L << 20;
        try (var volume = Fat32Volume.open(disk)) {
            offset = volume.contiguousFileOffset(bytes, "EFI", "EDK2", "QEMU_EFI.FD");
        }
        if (offset < ESP_OFFSET || offset > MEDIA_BYTES - 33 * SECTOR - bytes) {
            throw new IOException("Firmware extent falls outside the Setup media");
        }
        return new com.example.winavf.storage.VerifiedRegionUpdate().update(disk, control, offset, 0L, bytes,
                WindowsIsoBootRuntime.FIRMWARE_SHA, new File(context.getFilesDir(), "windows-firmware-control"));
    }

    static String firmwareEvidence(Path disk) {
        try (var volume = Fat32Volume.open(disk.toFile())) {
            byte[] firmware = volume.readFile(2L << 20, "EFI", "EDK2", "QEMU_EFI.FD");
            if (firmware == null) return "NOT_FOUND";
            return java.util.HexFormat.of().withUpperCase().formatHex(digest().digest(firmware));
        } catch (IOException error) {
            return "UNAVAILABLE:" + error.getClass().getSimpleName();
        }
    }

    static VerifiedBoot verifyBootFiles(Context context, Path disk) throws IOException {
        MediaProfile guided = guidedProfile(context);
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(disk.toFile(),
                ParcelFileDescriptor.MODE_READ_ONLY)) {
            String[] hashes = auditBootFiles(descriptor, ESP_OFFSET, MEDIA_BYTES - ESP_OFFSET - 33 * SECTOR);
            boolean fdt = SMP_FDT_PCI_EFI_SHA.equals(hashes[0])
                    || SMP_FDT_WDDM_EFI_SHA.equals(hashes[0])
                    || SMP_FDT_WDDM_PPTT_EFI_SHA.equals(hashes[0]);
            boolean smp = SMP_DISPLAY_EFI_SHA.equals(hashes[0]) || fdt;
            boolean fromIso = smp && hashes[1].equals(context.getSharedPreferences(
                    "windows_setup_provenance", Context.MODE_PRIVATE).getString(GENERATED_BOOT_HASH, ""));
            boolean guidedBoot = fromIso || guided != null && guided.bootWimSha.equals(hashes[1]);
            if ((!smp && !BOOT_EFI_SHA.equals(hashes[0]) && !NATIVE_DISPLAY_EFI_SHA.equals(hashes[0]))
                    || (!BOOT_WIM_SHA.equals(hashes[1]) && !guidedBoot))
                throw new IOException("The verified Windows Setup boot files have changed.");
            return new VerifiedBoot(guidedBoot, smp);
        }
    }


    static void setInstallApproval(Path disk, boolean approve) throws IOException {
        try (var descriptor = ParcelFileDescriptor.open(disk.toFile(), ParcelFileDescriptor.MODE_READ_WRITE)) {
            int result = setApproval(descriptor.getFd(), ESP_OFFSET,
                    MEDIA_BYTES - ESP_OFFSET - 33 * SECTOR, approve);
            if (result != 0) throw new IOException("Windows install approval could not be updated (" + result + ")");
        }
    }

    static void requireUnapprovedSetup(Path disk) throws IOException {
        try (var volume = Fat32Volume.open(disk.toFile())) {
            if (volume.exists("UAVF", "INSTALL.OK")) {
                throw new IOException("Automatic installation is staged on this disk. Choose another Windows Setup mode before opening read-only Setup.");
            }
        }
    }

    static void verifyInstalledBcd(Path disk, WindowsSetupLayout.Inspection layout) throws IOException {
        if (layout.state() != WindowsSetupLayout.State.NTFS_TARGET)
            throw new IOException("No NTFS Windows target was found");
        byte[] bcd = new byte[1024 * 1024];
        try (var descriptor = ParcelFileDescriptor.open(disk.toFile(), ParcelFileDescriptor.MODE_READ_ONLY)) {
            int size = readInstalledBcd(descriptor.getFd(), ESP_OFFSET,
                    MEDIA_BYTES - ESP_OFFSET - 33 * SECTOR, bcd);
            if (size <= 0 || size > bcd.length) throw new IOException("Windows boot preparation record or BCD is unavailable (" + size + ")");
            WindowsBcdAudit.verify(Arrays.copyOf(bcd, size), layout.diskGuid(), layout.targetGuid());
        }
    }

    static String[] auditBootFiles(ParcelFileDescriptor disk, long offset, long length) throws IOException {
        MessageDigest efi = digest(), wim = digest();
        int result = auditFat(disk.getFd(), offset, length, efi, wim);
        if (result != 0) throw new IOException("Windows Setup FAT audit failed (" + result + ").");
        HexFormat hex = HexFormat.of().withUpperCase();
        return new String[]{hex.formatHex(efi.digest()), hex.formatHex(wim.digest())};
    }

    static boolean installToolsAvailable(Context context) {
        try {
            String[] names = com.example.winavf.components.ComponentAssetStore.list(context, "windows-setup");
            return names != null && Arrays.asList(names).containsAll(Arrays.asList(INSTALL_TOOLS));
        } catch (IOException absent) {
            return false;
        }
    }

    static void verifyInstallTools(Context context, Path disk, boolean stage) throws IOException {
        File genDir = generatedToolsDir(context);
        byte[][] tools = new byte[INSTALL_TOOLS.length + 2][];
        for (int i = 0; i < INSTALL_TOOLS.length; i++) {
            File override = new File(genDir, INSTALL_TOOLS[i]);
            if (override.isFile()) {
                tools[i] = Files.readAllBytes(override.toPath());
            } else {
                try (var input = com.example.winavf.components.ComponentAssetStore.open(context, "windows-setup/" + INSTALL_TOOLS[i])) {
                    tools[i] = input.readNBytes(MAX_TOOL_BYTES + 1);
                }
            }
            if (tools[i].length == 0 || tools[i].length > MAX_TOOL_BYTES) {
                throw new IOException("Invalid Windows installation command asset");
            }
        }
        // Optional for older media. New media can stage the desktop-aware
        // Windows service alongside the existing Setup scripts.
        try (var input = com.example.winavf.components.ComponentAssetStore.open(context, "windows-setup/BROKER.EXE")) {
            tools[INSTALL_TOOLS.length] = input.readNBytes(MAX_BROKER_BYTES + 1);
            if (tools[INSTALL_TOOLS.length].length == 0 || tools[INSTALL_TOOLS.length].length > MAX_BROKER_BYTES)
                throw new IOException("Invalid Windows display broker asset");
        } catch (java.io.FileNotFoundException absent) {
            tools = Arrays.copyOf(tools, INSTALL_TOOLS.length);
        }
        if (tools.length > INSTALL_TOOLS.length) {
            File overrideXml = new File(genDir, "OFFLINE.XML");
            if (overrideXml.isFile()) {
                byte[] answer = Files.readAllBytes(overrideXml.toPath());
                if (answer.length == 0 || answer.length > MAX_TOOL_BYTES)
                    throw new IOException("Invalid Windows offline OOBE answer file");
                tools[INSTALL_TOOLS.length + 1] = answer;
            } else {
                try (var input = com.example.winavf.components.ComponentAssetStore.open(context, "windows-setup/OFFLINE.XML")) {
                    byte[] answer = input.readNBytes(MAX_TOOL_BYTES + 1);
                    if (answer.length == 0 || answer.length > MAX_TOOL_BYTES)
                        throw new IOException("Invalid Windows offline OOBE answer file");
                    tools[INSTALL_TOOLS.length + 1] = answer;
                } catch (java.io.FileNotFoundException absent) {
                    tools = Arrays.copyOf(tools, INSTALL_TOOLS.length + 1);
                }
            }
        }
        try (var descriptor = ParcelFileDescriptor.open(disk.toFile(), stage
                ? ParcelFileDescriptor.MODE_READ_WRITE : ParcelFileDescriptor.MODE_READ_ONLY)) {
            int result = checkInstallTools(descriptor.getFd(), ESP_OFFSET,
                    MEDIA_BYTES - ESP_OFFSET - 33 * SECTOR, tools, stage);
            if (result != 0) throw new IOException("Windows installation command audit failed (" + result + ").");
        }
    }

    static void verifyFreshGpt(Path disk) throws IOException {
        if (WindowsSetupLayout.read(disk) != WindowsSetupLayout.State.FRESH) {
            throw new IOException("The Windows target has already been partitioned");
        }
    }

    static void publish(Path candidate, Path workspace) throws IOException {
        int result = renameNew(candidate.toString(), workspace.toString());
        if (result != 0) throw new IOException("Could not publish a new Windows disk (errno " + result + ").");
    }

    /** Assemble only into an empty staging path. The caller still has to stage and audit the boot runtime. */
    static void buildIsoSource(Context context, ParcelFileDescriptor iso, Path candidate, Path partsDirectory)
            throws IOException {
        buildIsoSource(context, iso, candidate, partsDirectory, WindowsSetupLayout.DEFAULT_DISK_GIB);
    }

    static void buildIsoSource(Context context, ParcelFileDescriptor iso, Path candidate, Path partsDirectory,
                               int diskSizeGib) throws IOException {
        try (var payload = WindowsInstallIso.openPayload(context, iso, false)) {
            List<Path> parts = WindowsWimPayload.split(payload, partsDirectory, SPLIT_WIM_PART_BYTES);
            WindowsSetupLayout.createFresh(candidate, diskSizeGib);
            try (var destination = ParcelFileDescriptor.open(candidate.toFile(),
                    ParcelFileDescriptor.MODE_READ_WRITE)) {
                int result = createSource(iso.getFd(), destination.getFd(), ESP_OFFSET, SOURCE_PARTITION_BYTES);
                if (result != 0) throw new IOException("Could not stage Windows ISO files (" + result + ").");
                putParts(destination, ESP_OFFSET, SOURCE_PARTITION_BYTES, parts, false);
            }
            verifyFreshGpt(candidate);
        }
    }

    static void putParts(ParcelFileDescriptor destination, long offset, long length, List<Path> parts)
            throws IOException {
        putParts(destination, offset, length, parts, true);
    }

    private static void putParts(ParcelFileDescriptor destination, long offset, long length, List<Path> parts,
                                 boolean replaceExisting)
            throws IOException {
        if (parts.size() < 2 || parts.size() > 9)
            throw new IOException("Expected between two and nine split WIM parts.");
        List<ParcelFileDescriptor> inputs = new ArrayList<>();
        try {
            for (int index = 0; index < parts.size(); index++) {
                String expected = index == 0 ? "install.swm" : "install" + (index + 1) + ".swm";
                if (!parts.get(index).getFileName().toString().equals(expected))
                    throw new IOException("Unexpected SWM sequence.");
                inputs.add(ParcelFileDescriptor.open(parts.get(index).toFile(), ParcelFileDescriptor.MODE_READ_ONLY));
            }
            int[] descriptors = inputs.stream().mapToInt(ParcelFileDescriptor::getFd).toArray();
            int result = replaceExisting ? writeParts(destination.getFd(), offset, length, descriptors)
                    : writeNewParts(destination.getFd(), offset, length, descriptors);
            if (result != 0) throw new IOException("Windows Setup FAT write/readback failed (" + result + ").");
        } finally {
            for (ParcelFileDescriptor input : inputs) {
                try { input.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new AssertionError(error); }
    }

    private static String sha(java.io.InputStream input) throws IOException {
        MessageDigest digest = digest();
        byte[] buffer = new byte[1024 * 1024];
        for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read);
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }

    private static native int writeParts(int output, long offset, long length, int[] parts);
    private static native int writeNewParts(int output, long offset, long length, int[] parts);
    private static native int createSource(int iso, int output, long offset, long length);
    private static native int createRecoverySource(int iso, int output, long offset, long length, int command);
    private static native int stageIsoBootRuntime(
            int output, long offset, long length, int wim, int loader, int bcd, int firmware);
    private static native int auditFat(int input, long offset, long length, MessageDigest efi, MessageDigest wim);
    private static native int auditRecoveryFat(int input, long offset, long length, MessageDigest efi, MessageDigest wim);
    private static native int checkInstallTools(int fd, long offset, long length, byte[][] tools, boolean write);
    private static native int readInstalledBcd(int fd, long offset, long length, byte[] output);
    private static native int setApproval(int fd, long offset, long length, boolean approve);
    private static native int renameNew(String from, String to);
}
