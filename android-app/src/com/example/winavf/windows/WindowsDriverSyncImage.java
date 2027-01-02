// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/**
 * Pure-Java FAT32 image builder for the read-only `driver-sync.img` (`UAVFSYNC`) disk attached
 * to the Windows VM on startup whenever drivers, GPU acceleration, display config, or disk resize
 * need to be synchronized into the guest.
 *
 * Produces a standard MBR + single FAT32 LBA partition (offset 1 MiB, 4 KiB clusters, LFN entries
 * for exact long filenames like `driver-manifest.json` and `openavf-driver-sync.ps1`) mountable
 * directly by Windows 11 ARM64 (`Get-Volume -FileSystemLabel 'UAVFSYNC'`).
 */
public final class WindowsDriverSyncImage {
    public static final String VOLUME_LABEL = "UAVFSYNC";
    private static final int SECTOR = 512;
    private static final int PART_START_LBA = 2048; // 1 MiB alignment
    private static final int SECTORS_PER_CLUSTER = 8; // 4 KiB cluster
    private static final int CLUSTER_BYTES = SECTOR * SECTORS_PER_CLUSTER;
    private static final int RESERVED_SECTORS = 32;
    private static final int NUM_FATS = 2;
    // FAT32 requires >= 65525 clusters; with 512B/sector * 1 sec/cluster = 33 MiB, OR with 1-sector clusters = 34 MiB!
    // Use 1 sector per cluster (512B) + 66000 data clusters -> ~34 MiB total image, 100% spec-compliant FAT32!
    private static final int MIN_FAT32_CLUSTERS = 66_000;

    private record EntryData(String name, byte[] bytes) {}

    private WindowsDriverSyncImage() {}

    /**
     * Builds `outImage` containing `driver-manifest.json`, `sync-config.json`,
     * `openavf-driver-sync.ps1`, and all files inside `driverDir` placed under `drivers/`.
     */
    public static File build(
            File outImage,
            WindowsWorkspaceConfig.Config cfg,
            WindowsDriverManifest.Manifest manifest,
            File driverDir
    ) throws IOException {
        Map<String, byte[]> rootFiles = new LinkedHashMap<>();
        byte[] manifestBytes;
        try {
            manifestBytes = (manifest.toJson(cfg).toString(2) + "\r\n").getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IOException("Failed to serialize driver-manifest.json", e);
        }
        rootFiles.put("driver-manifest.json", manifestBytes);

        byte[] syncConfigBytes;
        try {
            syncConfigBytes = (new JSONObject()
                    .put("packVersion", manifest.packVersion())
                    .put("gpuAccelEnabled", cfg.gpuAccelEnabled())
                    .put("displayWidth", cfg.resolutionWidth())
                    .put("displayHeight", cfg.resolutionHeight())
                    .put("displayRefreshHz", cfg.refreshHz())
                    .put("pendingDiskExpand", cfg.pendingDiskExpand())
                    .put("syncNonce", System.currentTimeMillis())
                    .toString(2) + "\r\n").getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IOException("Failed to build sync-config.json", e);
        }
        rootFiles.put("sync-config.json", syncConfigBytes);
        rootFiles.put("openavf-driver-sync.ps1",
                WindowsUnattendGenerator.generateDriverSyncScript().getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> driverFiles = new LinkedHashMap<>();
        if (driverDir != null && driverDir.isDirectory()) {
            collectDriverFiles(driverDir, driverFiles);
        }

        writeFat32Image(outImage, rootFiles, driverFiles);
        return outImage;
    }

    private static void collectDriverFiles(File dir, Map<String, byte[]> out) throws IOException {
        File[] list = dir.listFiles();
        if (list == null) return;
        Arrays.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : list) {
            if (f.isDirectory()) {
                collectDriverFiles(f, out);
            } else if (f.isFile() && f.length() <= 32L * 1024 * 1024) {
                out.put(f.getName(), Files.readAllBytes(f.toPath()));
            }
        }
    }

    private static void writeFat32Image(
            File outImage,
            Map<String, byte[]> rootFiles,
            Map<String, byte[]> driverFiles
    ) throws IOException {
        // Compute total payload size to size cluster count cleanly (always >= 66000 clusters for strict FAT32)
        long payloadBytes = 0L;
        for (byte[] b : rootFiles.values()) payloadBytes += b.length + 4096;
        for (byte[] b : driverFiles.values()) payloadBytes += b.length + 4096;

        int spc = 1; // 512B clusters keep minimum FAT32 image compact (~34 MiB) while supporting up to 128 MiB payload
        int clusSize = SECTOR * spc;
        if (payloadBytes > 24L * 1024 * 1024) {
            spc = 8; // 4 KiB clusters for larger driver packs
            clusSize = SECTOR * spc;
        }
        int neededClusters = (int) ((payloadBytes / clusSize) + 256);
        int dataClusters = Math.max(MIN_FAT32_CLUSTERS, neededClusters);
        int fatEntries = dataClusters + 2;
        int fatSectors = (fatEntries * 4 + SECTOR - 1) / SECTOR;
        int partSectors = RESERVED_SECTORS + NUM_FATS * fatSectors + dataClusters * spc;
        long totalSectors = (long) PART_START_LBA + partSectors;
        long totalBytes = totalSectors * SECTOR;

        // FAT table in memory (~264 KiB)
        int[] fat = new int[fatEntries];
        fat[0] = 0x0FFFFFF8;
        fat[1] = 0x0FFFFFFF;
        int nextCluster = 2;

        // Allocate root directory cluster (cluster 2) and optional drivers/ subdirectory cluster
        int rootCluster = nextCluster++;
        fat[rootCluster] = 0x0FFFFFFF;
        int driversDirCluster = -1;
        if (!driverFiles.isEmpty()) {
            driversDirCluster = nextCluster++;
            fat[driversDirCluster] = 0x0FFFFFFF;
        }

        // Allocate clusters for every file in root and drivers/
        record PlacedFile(String name, byte[] data, int firstCluster, int clusterCount) {}
        List<PlacedFile> placedRoot = new ArrayList<>();
        for (var e : rootFiles.entrySet()) {
            int count = Math.max(1, (e.getValue().length + clusSize - 1) / clusSize);
            int first = nextCluster;
            for (int i = 0; i < count; i++) {
                fat[nextCluster] = (i + 1 < count) ? (nextCluster + 1) : 0x0FFFFFFF;
                nextCluster++;
            }
            placedRoot.add(new PlacedFile(e.getKey(), e.getValue(), first, count));
        }
        List<PlacedFile> placedDrivers = new ArrayList<>();
        for (var e : driverFiles.entrySet()) {
            int count = Math.max(1, (e.getValue().length + clusSize - 1) / clusSize);
            int first = nextCluster;
            for (int i = 0; i < count; i++) {
                fat[nextCluster] = (i + 1 < count) ? (nextCluster + 1) : 0x0FFFFFFF;
                nextCluster++;
            }
            placedDrivers.add(new PlacedFile(e.getKey(), e.getValue(), first, count));
        }

        // Build directory entry streams (may span multiple clusters if many files!)
        List<byte[]> rootDirRecords = new ArrayList<>();
        rootDirRecords.add(volumeLabelEntry(VOLUME_LABEL));
        int shortSeq = 1;
        if (driversDirCluster > 0) {
            addDirEntryWithLfn(rootDirRecords, "drivers", shortSeq++, (byte) 0x10, driversDirCluster, 0);
        }
        for (PlacedFile pf : placedRoot) {
            addDirEntryWithLfn(rootDirRecords, pf.name(), shortSeq++, (byte) 0x20, pf.firstCluster(), pf.data().length);
        }
        byte[] rootDirBytes = concatRecords(rootDirRecords);
        int rootDirExtraClusters = Math.max(0, (rootDirBytes.length + clusSize - 1) / clusSize - 1);
        List<Integer> rootClusters = new ArrayList<>();
        rootClusters.add(rootCluster);
        for (int i = 0; i < rootDirExtraClusters; i++) {
            int c = nextCluster++;
            fat[rootClusters.get(rootClusters.size() - 1)] = c;
            fat[c] = 0x0FFFFFFF;
            rootClusters.add(c);
        }

        byte[] driversDirBytes = new byte[0];
        List<Integer> drvDirClusters = new ArrayList<>();
        if (driversDirCluster > 0) {
            List<byte[]> drvRecords = new ArrayList<>();
            drvRecords.add(dotEntry(".", driversDirCluster));
            drvRecords.add(dotEntry("..", 0));
            int drvSeq = 1;
            for (PlacedFile pf : placedDrivers) {
                addDirEntryWithLfn(drvRecords, pf.name(), drvSeq++, (byte) 0x20, pf.firstCluster(), pf.data().length);
            }
            driversDirBytes = concatRecords(drvRecords);
            drvDirClusters.add(driversDirCluster);
            int extra = Math.max(0, (driversDirBytes.length + clusSize - 1) / clusSize - 1);
            for (int i = 0; i < extra; i++) {
                int c = nextCluster++;
                fat[drvDirClusters.get(drvDirClusters.size() - 1)] = c;
                fat[c] = 0x0FFFFFFF;
                drvDirClusters.add(c);
            }
        }

        // Write sparse FAT32 image cleanly using RandomAccessFile
        File parent = outImage.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent, outImage.getName() + ".tmp");
        try (var raf = new java.io.RandomAccessFile(tmp, "rw")) {
            raf.setLength(totalBytes);

            // 1. MBR at LBA 0
            byte[] mbr = new byte[SECTOR];
            ByteBuffer mb = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN);
            mbr[446] = 0x00;
            mbr[446 + 4] = 0x0C; // FAT32 LBA
            mb.putInt(446 + 8, PART_START_LBA);
            mb.putInt(446 + 12, partSectors);
            mbr[510] = 0x55;
            mbr[511] = (byte) 0xAA;
            raf.seek(0L);
            raf.write(mbr);

            // 2. FAT32 Boot Sector (VBR) at PART_START_LBA and backup at PART_START_LBA + 6
            long partOffset = (long) PART_START_LBA * SECTOR;
            byte[] vbr = buildVbr(spc, fatSectors, partSectors, rootCluster);
            raf.seek(partOffset);
            raf.write(vbr);
            raf.seek(partOffset + 6L * SECTOR);
            raf.write(vbr);

            // 3. FSInfo sector at PART_START_LBA + 1 and backup at +7
            byte[] fsinfo = buildFsInfo(dataClusters - (nextCluster - 2), nextCluster);
            raf.seek(partOffset + SECTOR);
            raf.write(fsinfo);
            raf.seek(partOffset + 7L * SECTOR);
            raf.write(fsinfo);

            // 4. Write FAT1 and FAT2
            byte[] fatBytes = new byte[fatSectors * SECTOR];
            ByteBuffer fb = ByteBuffer.wrap(fatBytes).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < fat.length; i++) fb.putInt(i * 4, fat[i]);
            long fat1Off = partOffset + (long) RESERVED_SECTORS * SECTOR;
            raf.seek(fat1Off);
            raf.write(fatBytes);
            raf.seek(fat1Off + (long) fatSectors * SECTOR);
            raf.write(fatBytes);

            // 5. Write cluster data (root dir, drivers/ dir, and files)
            long dataStartOff = fat1Off + (long) NUM_FATS * fatSectors * SECTOR;
            writeClusterChain(raf, dataStartOff, clusSize, rootClusters, rootDirBytes);
            if (!drvDirClusters.isEmpty()) {
                writeClusterChain(raf, dataStartOff, clusSize, drvDirClusters, driversDirBytes);
            }
            for (PlacedFile pf : placedRoot) {
                raf.seek(dataStartOff + (long) (pf.firstCluster() - 2) * clusSize);
                raf.write(pf.data());
            }
            for (PlacedFile pf : placedDrivers) {
                raf.seek(dataStartOff + (long) (pf.firstCluster() - 2) * clusSize);
                raf.write(pf.data());
            }
            raf.getFD().sync();
        }
        if (outImage.exists()) outImage.delete();
        if (!tmp.renameTo(outImage)) {
            Files.move(tmp.toPath(), outImage.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeClusterChain(
            java.io.RandomAccessFile raf, long dataStartOff, int clusSize, List<Integer> clusters, byte[] data
    ) throws IOException {
        int off = 0;
        for (int c : clusters) {
            if (off >= data.length) break;
            int len = Math.min(clusSize, data.length - off);
            raf.seek(dataStartOff + (long) (c - 2) * clusSize);
            raf.write(data, off, len);
            off += len;
        }
    }

    private static byte[] buildVbr(int spc, int fatSectors, int partSectors, int rootCluster) {
        byte[] s = new byte[SECTOR];
        ByteBuffer bb = ByteBuffer.wrap(s).order(ByteOrder.LITTLE_ENDIAN);
        s[0] = (byte) 0xEB; s[1] = 0x58; s[2] = (byte) 0x90;
        System.arraycopy("MSWIN4.1".getBytes(StandardCharsets.US_ASCII), 0, s, 3, 8);
        bb.putShort(11, (short) SECTOR);
        s[13] = (byte) spc;
        bb.putShort(14, (short) RESERVED_SECTORS);
        s[16] = (byte) NUM_FATS;
        bb.putShort(17, (short) 0);
        bb.putShort(19, (short) 0);
        s[21] = (byte) 0xF8;
        bb.putShort(22, (short) 0);
        bb.putShort(24, (short) 63);
        bb.putShort(26, (short) 255);
        bb.putInt(28, PART_START_LBA);
        bb.putInt(32, partSectors);
        bb.putInt(36, fatSectors);
        bb.putShort(40, (short) 0);
        bb.putShort(42, (short) 0);
        bb.putInt(44, rootCluster);
        bb.putShort(48, (short) 1); // FSInfo
        bb.putShort(50, (short) 6); // Backup boot sector
        s[64] = (byte) 0x80;
        s[66] = 0x29;
        bb.putInt(67, 0x4F415646); // Serial "OAVF"
        System.arraycopy(padAscii(VOLUME_LABEL, 11), 0, s, 71, 11);
        System.arraycopy("FAT32   ".getBytes(StandardCharsets.US_ASCII), 0, s, 82, 8);
        s[510] = 0x55; s[511] = (byte) 0xAA;
        return s;
    }

    private static byte[] buildFsInfo(int freeClusters, int nextFree) {
        byte[] s = new byte[SECTOR];
        ByteBuffer bb = ByteBuffer.wrap(s).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x41615252);
        bb.putInt(484, 0x61417272);
        bb.putInt(488, Math.max(0, freeClusters));
        bb.putInt(492, nextFree);
        s[510] = 0x55; s[511] = (byte) 0xAA;
        return s;
    }

    private static byte[] volumeLabelEntry(String label) {
        byte[] e = new byte[32];
        System.arraycopy(padAscii(label, 11), 0, e, 0, 11);
        e[11] = 0x08;
        return e;
    }

    private static byte[] dotEntry(String name, int cluster) {
        byte[] e = new byte[32];
        System.arraycopy(padAscii(name, 11), 0, e, 0, 11);
        e[11] = 0x10;
        ByteBuffer bb = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(20, (short) ((cluster >>> 16) & 0xFFFF));
        bb.putShort(26, (short) (cluster & 0xFFFF));
        return e;
    }

    private static void addDirEntryWithLfn(
            List<byte[]> out, String longName, int seq, byte attr, int firstCluster, int fileSize
    ) {
        byte[] shortName = makeShort83Name(longName, seq);
        byte checksum = lfnChecksum(shortName);

        // Emit VFAT LFN entries in reverse sequence order so Windows sees exact filenames
        int parts = (longName.length() + 12) / 13;
        for (int p = parts; p >= 1; p--) {
            byte[] lfn = new byte[32];
            lfn[0] = (byte) (p | (p == parts ? 0x40 : 0));
            lfn[11] = 0x0F;
            lfn[13] = checksum;
            int base = (p - 1) * 13;
            int[] offsets = {1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30};
            for (int i = 0; i < 13; i++) {
                int idx = base + i;
                char ch;
                if (idx < longName.length()) ch = longName.charAt(idx);
                else if (idx == longName.length()) ch = 0x0000;
                else ch = 0xFFFF;
                lfn[offsets[i]] = (byte) (ch & 0xFF);
                lfn[offsets[i] + 1] = (byte) ((ch >>> 8) & 0xFF);
            }
            out.add(lfn);
        }

        byte[] sfn = new byte[32];
        System.arraycopy(shortName, 0, sfn, 0, 11);
        sfn[11] = attr;
        ByteBuffer bb = ByteBuffer.wrap(sfn).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(20, (short) ((firstCluster >>> 16) & 0xFFFF));
        bb.putShort(26, (short) (firstCluster & 0xFFFF));
        bb.putInt(28, fileSize);
        out.add(sfn);
    }

    private static byte[] makeShort83Name(String longName, int seq) {
        String upper = longName.toUpperCase(Locale.ROOT);
        int dot = upper.lastIndexOf('.');
        String base = dot > 0 ? upper.substring(0, dot) : upper;
        String ext = dot > 0 ? upper.substring(dot + 1) : "";
        base = base.replaceAll("[^A-Z0-9_]", "");
        ext = ext.replaceAll("[^A-Z0-9_]", "");
        if (ext.length() > 3) ext = ext.substring(0, 3);
        String suffix = "~" + seq;
        int maxBase = 8 - suffix.length();
        String shortBase = (base.length() > maxBase ? base.substring(0, maxBase) : base) + suffix;
        byte[] res = new byte[11];
        Arrays.fill(res, (byte) ' ');
        byte[] bb = shortBase.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bb, 0, res, 0, Math.min(8, bb.length));
        byte[] eb = ext.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(eb, 0, res, 8, Math.min(3, eb.length));
        return res;
    }

    private static byte lfnChecksum(byte[] shortName) {
        int sum = 0;
        for (int i = 0; i < 11; i++) {
            sum = (((sum & 1) << 7) + ((sum & 0xFF) >>> 1) + (shortName[i] & 0xFF)) & 0xFF;
        }
        return (byte) sum;
    }

    private static byte[] padAscii(String s, int len) {
        byte[] out = new byte[len];
        Arrays.fill(out, (byte) ' ');
        byte[] src = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(src, 0, out, 0, Math.min(len, src.length));
        return out;
    }

    private static byte[] concatRecords(List<byte[]> records) {
        byte[] out = new byte[records.size() * 32];
        for (int i = 0; i < records.size(); i++) {
            System.arraycopy(records.get(i), 0, out, i * 32, 32);
        }
        return out;
    }
}
