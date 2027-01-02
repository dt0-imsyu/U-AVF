// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;

/** Read-only checks for the first-boot disk and the partitions created by Windows Setup. */
final class WindowsSetupLayout {
    static final int SECTOR = 512;
    static final int TABLE_BYTES = 128 * 128;
    static final long GIB = 1024L * 1024 * 1024;
    static final long MEDIA_BYTES = 9126805504L;
    static final int MIN_DISK_GIB = 28;
    static final int DEFAULT_DISK_GIB = 64;
    static final int MAX_DISK_GIB = 256;
    static final long TARGET_BYTES = MEDIA_BYTES + DEFAULT_DISK_GIB * GIB;
    static final long MIN_TARGET_BYTES = MEDIA_BYTES + 24L * GIB;
    static final long RECOVERY_BYTES = 3L * 1024 * 1024 * 1024;
    private static final long LAST_LBA = TARGET_BYTES / SECTOR - 1;
    private static final long TARGET_START = MEDIA_BYTES / SECTOR;
    private static final String FRESH_SHA =
            "5f364daa0d62768e0f46108973f743d1a3b9b5bd29e77ecb60cccd123f23e02e";
    private static final byte[] GPT_SIGNATURE = "EFI PART".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DISK_GUID = HexFormat.of().parseHex("42de74cab0157e4ea6869c21e2d41320");
    private static final byte[] SOURCE_ENTRY = java.util.Base64.getDecoder().decode(
            "KHMqwR/40hG6SwCgyT7JOw2RMHRrZE1Ji6R8TH5GL6kACAAAAAAAAN7/DwEAAAAAAAAAAAAAAABXAGkAbgBkAG8AdwBzACAAUwBlAHQAdQBwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    private static final String BASIC_DATA = "a2a0d0ebe5b9334487c068b6b72699c7";
    private static final String MSR = "16e3c9e35c0bb84d817df92df00215ae";
    private static final String RECOVERY = "a4bb94ded106404da16abfd50179d6ac";

    enum State { FRESH, PARTITIONED, NTFS_TARGET }
    record Inspection(State state, byte[] diskGuid, byte[] targetGuid) {}
    record Geometry(byte[] prefix, byte[] entries, byte[] tail) {}

    private WindowsSetupLayout() {}

    /** Total raw image size in bytes for a requested Windows C: capacity in GiB. */
    static long totalBytesForDiskGib(int diskSizeGib) {
        int clamped = Math.max(MIN_DISK_GIB, Math.min(MAX_DISK_GIB, diskSizeGib));
        return MEDIA_BYTES + clamped * GIB;
    }

    /** Returns the Windows target capacity in GiB for an existing workspace raw file. */
    static int diskGibForTotalBytes(long totalBytes) {
        if (totalBytes <= MEDIA_BYTES) return 0;
        return (int) Math.round((totalBytes - MEDIA_BYTES) / (double) GIB);
    }

    static boolean isSupportedDiskSize(long totalBytes) {
        return totalBytes >= MIN_TARGET_BYTES
                && totalBytes <= MEDIA_BYTES + MAX_DISK_GIB * GIB
                && (totalBytes % SECTOR) == 0;
    }

    /** Create the same GPT layout as the verified setup template, with a blank source and target. */
    static void createFresh(Path staging) throws IOException {
        createFresh(staging, DEFAULT_DISK_GIB);
    }

    /** Create a sparse fresh GPT disk with the requested Windows partition capacity in GiB. */
    static void createFresh(Path staging, int diskSizeGib) throws IOException {
        long totalBytes = totalBytesForDiskGib(diskSizeGib);
        long lastLba = totalBytes / SECTOR - 1;
        Geometry geometry = freshGeometry(lastLba);
        if (verify(geometry.prefix(), geometry.entries(), geometry.tail(), lastLba) != 0)
            throw new IOException("Generated Windows Setup GPT is not fresh");
        createDisk(staging, totalBytes, geometry);
    }

    /**
     * Safely expands an existing Windows sparse virtual disk to {@code newDiskSizeGib} GiB:
     * validates current GPT, zeroes the old backup GPT, extends the sparse file, and writes
     * updated primary and backup GPT headers with the expanded lastUsableLba.
     */
    static void expandDisk(Path disk, int newDiskSizeGib) throws IOException {
        long newTotalBytes = totalBytesForDiskGib(newDiskSizeGib);
        try (FileChannel ch = FileChannel.open(disk, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            long oldTotalBytes = ch.size();
            if (!isSupportedDiskSize(oldTotalBytes)) {
                throw new IOException("Unexpected Windows Setup disk size");
            }
            if (newTotalBytes <= oldTotalBytes) {
                throw new IOException("New disk size must be larger than current size");
            }
            long oldLastLba = oldTotalBytes / SECTOR - 1;
            byte[] prefix = readAt(ch, 0, 2 * SECTOR);
            byte[] entries = readAt(ch, 2 * SECTOR, TABLE_BYTES);
            byte[] oldTail = readAt(ch, oldTotalBytes - (TABLE_BYTES + SECTOR), TABLE_BYTES + SECTOR);
            // Validate existing GPT before touching any byte.
            verify(prefix, entries, oldTail, oldLastLba);

            long newLastLba = newTotalBytes / SECTOR - 1;
            Geometry updated = geometry(entries, newLastLba, DISK_GUID);
            // Validate updated GPT in memory before writing.
            verify(updated.prefix(), updated.entries(), updated.tail(), newLastLba);

            // Clear old backup GPT table + header so Windows Disk Management sees clean unallocated space.
            ch.position(oldTotalBytes - (TABLE_BYTES + SECTOR));
            write(ch, new byte[TABLE_BYTES + SECTOR]);
            // Write new backup GPT at the new end of the sparse file (extends file sparsely).
            ch.position(newTotalBytes - updated.tail().length);
            write(ch, updated.tail());
            // Update protective MBR + primary GPT header + entries.
            ch.position(0);
            write(ch, updated.prefix());
            write(ch, updated.entries());
            ch.force(true);
        }
    }

    /**
     * Resets an interrupted Windows Setup disk back to {@link State#FRESH} while keeping Partition 1
     * (the 8.5 GiB FAT32 Setup ESP containing WinPE and `sources/install*.swm`) 100% intact.
     * This lets an interrupted WinPE/DISM installation resume cleanly in seconds without re-splitting
     * the 7+ GiB `install.wim`.
     */
    static void resetToFresh(Path disk) throws IOException {
        try (FileChannel ch = FileChannel.open(disk, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            long totalBytes = ch.size();
            if (!isSupportedDiskSize(totalBytes)) {
                throw new IOException("Unexpected Windows Setup disk size");
            }
            long lastLba = totalBytes / SECTOR - 1;
            byte[] prefix = readAt(ch, 0, 2 * SECTOR);
            byte[] entries = readAt(ch, 2 * SECTOR, TABLE_BYTES);
            byte[] tail = readAt(ch, totalBytes - (TABLE_BYTES + SECTOR), TABLE_BYTES + SECTOR);
            // Verify Partition 1 (Setup ESP) and disk GUID are valid before resetting target partitions.
            long firstBasic = verify(prefix, entries, tail, lastLba);
            if (firstBasic == 0) return; // Already FRESH

            Geometry fresh = freshGeometry(lastLba);
            if (verify(fresh.prefix(), fresh.entries(), fresh.tail(), lastLba) != 0) {
                throw new IOException("Generated fresh GPT verification failed");
            }
            // Wipe any leftover NTFS/MSR boot header after the Setup ESP so WinPE DiskPart starts clean.
            byte[] zeroBlock = new byte[64 * 1024];
            if (firstBasic > 0 && firstBasic * SECTOR + zeroBlock.length <= totalBytes - fresh.tail().length) {
                ch.position(firstBasic * SECTOR);
                write(ch, zeroBlock);
            }
            long defaultNtfsPos = 8929280L * 1024L; // offset=8929280 KB used by INSTALL.CMD
            if (defaultNtfsPos >= MEDIA_BYTES && defaultNtfsPos + zeroBlock.length <= totalBytes - fresh.tail().length) {
                ch.position(defaultNtfsPos);
                write(ch, zeroBlock);
            }
            ch.position(0);
            write(ch, fresh.prefix());
            write(ch, fresh.entries());
            ch.position(totalBytes - fresh.tail().length);
            write(ch, fresh.tail());
            ch.force(true);
        }
    }

    private static byte[] readAt(FileChannel ch, long pos, int len) throws IOException {
        byte[] buf = new byte[len];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        ch.position(pos);
        while (bb.hasRemaining()) {
            if (ch.read(bb) <= 0) throw new IOException("Unexpected EOF reading Windows Setup GPT");
        }
        return buf;
    }

    /** A second, uniquely identified disk containing only a Windows recovery ESP. */
    static void createRecovery(Path staging) throws IOException {
        createDisk(staging, RECOVERY_BYTES, recoveryGeometry());
    }

    static Geometry recoveryGeometry() {
        byte[] entries = new byte[TABLE_BYTES];
        System.arraycopy(SOURCE_ENTRY, 0, entries, 0, SOURCE_ENTRY.length);
        var entry = littleEndian(entries);
        entry.position(16);
        entry.put(randomGuid()).putLong(2048).putLong(RECOVERY_BYTES / SECTOR - 34);
        return geometry(entries, RECOVERY_BYTES / SECTOR - 1, randomGuid());
    }

    private static byte[] randomGuid() {
        var id = java.util.UUID.randomUUID();
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt((int) (id.getMostSignificantBits() >>> 32))
                .putShort((short) (id.getMostSignificantBits() >>> 16))
                .putShort((short) id.getMostSignificantBits())
                .order(ByteOrder.BIG_ENDIAN).putLong(id.getLeastSignificantBits()).array();
    }

    private static void createDisk(Path staging, long bytes, Geometry geometry) throws IOException {
        try (FileChannel disk = FileChannel.open(staging, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
            write(disk, geometry.prefix());
            write(disk, geometry.entries());
            disk.position(bytes - geometry.tail().length);
            write(disk, geometry.tail());
            disk.force(true);
        }
    }

    static Geometry freshGeometry() {
        return freshGeometry(LAST_LBA);
    }

    static Geometry freshGeometry(long lastLba) {
        byte[] entries = new byte[TABLE_BYTES];
        System.arraycopy(SOURCE_ENTRY, 0, entries, 0, SOURCE_ENTRY.length);
        return geometry(entries, lastLba, DISK_GUID);
    }

    private static Geometry geometry(byte[] entries, long lastLba, byte[] diskGuid) {
        int tableCrc = crc(entries, entries.length);
        byte[] prefix = new byte[2 * SECTOR];
        prefix[448] = 2;
        prefix[450] = (byte) 0xee;
        Arrays.fill(prefix, 451, 454, (byte) 0xff);
        littleEndian(prefix).putInt(454, 1).putInt(458, (int) lastLba);
        prefix[510] = 0x55;
        prefix[511] = (byte) 0xaa;
        System.arraycopy(header(1, lastLba, 2, lastLba, diskGuid, tableCrc), 0, prefix, SECTOR, SECTOR);
        byte[] tail = Arrays.copyOf(entries, TABLE_BYTES + SECTOR);
        System.arraycopy(header(lastLba, 1, lastLba - 32, lastLba, diskGuid, tableCrc),
                0, tail, TABLE_BYTES, SECTOR);
        return new Geometry(prefix, entries, tail);
    }

    private static byte[] header(long current, long alternate, long entries,
                                 long lastLba, byte[] diskGuid, int tableCrc) {
        byte[] sector = new byte[SECTOR];
        var fields = littleEndian(sector);
        fields.put(GPT_SIGNATURE).putInt(0x00010000).putInt(92).position(24);
        fields.putLong(current).putLong(alternate).putLong(34).putLong(lastLba - 33);
        fields.put(diskGuid).putLong(entries).putInt(128).putInt(128).putInt(tableCrc);
        fields.putInt(16, crc(sector, 92));
        return sector;
    }

    private static void write(FileChannel disk, byte[] bytes) throws IOException {
        var buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            if (disk.write(buffer) <= 0) throw new IOException("Could not write Windows Setup GPT");
        }
    }

    static State read(Path disk) throws IOException {
        return inspect(disk).state();
    }

    static Inspection inspect(Path disk) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(disk.toFile(), "r")) {
            long totalBytes = file.length();
            if (!isSupportedDiskSize(totalBytes)) throw new IOException("Unexpected Windows Setup disk size");
            long lastLba = totalBytes / SECTOR - 1;
            byte[] prefix = new byte[2 * SECTOR], tail = new byte[TABLE_BYTES + SECTOR];
            byte[] entries = new byte[TABLE_BYTES];
            file.readFully(prefix);
            file.readFully(entries);
            file.seek(totalBytes - tail.length);
            file.readFully(tail);
            long firstBasic = verify(prefix, entries, tail, lastLba);
            if (firstBasic == 0) return new Inspection(State.FRESH, null, null);
            if (firstBasic < 0) return new Inspection(State.PARTITIONED, null, null);
            byte[] sector = new byte[SECTOR];
            file.seek(firstBasic * SECTOR);
            file.readFully(sector);
            if (!isNtfsBootSector(sector)) return new Inspection(State.PARTITIONED, null, null);
            var partitions = littleEndian(entries);
            for (int at = 128; at < TABLE_BYTES; at += 128) {
                if (partitions.getLong(at + 32) == firstBasic
                        && BASIC_DATA.equals(HexFormat.of().formatHex(entries, at, at + 16))) {
                    return new Inspection(State.NTFS_TARGET, DISK_GUID.clone(),
                            Arrays.copyOfRange(entries, at + 16, at + 32));
                }
            }
            throw new IOException("Windows Setup NTFS target changed");
        }
    }

    static boolean isNtfsBootSector(byte[] sector) {
        return sector.length == SECTOR
                && new String(sector, 3, 8, StandardCharsets.US_ASCII).equals("NTFS    ")
                && Short.toUnsignedInt(littleEndian(sector).getShort(11)) == SECTOR
                && sector[510] == 0x55 && sector[511] == (byte) 0xaa;
    }

    /** Backwards-compatible verify for default 64 GiB geometry. */
    static long verify(byte[] prefix, byte[] entries, byte[] tail) throws IOException {
        return verify(prefix, entries, tail, LAST_LBA);
    }

    /** Returns zero for fresh GPT, -1 without a basic partition, or the basic partition LBA. */
    static long verify(byte[] prefix, byte[] entries, byte[] tail, long lastLba) throws IOException {
        long lastUsable = lastLba - 33;
        if (Arrays.mismatch(entries, 0, TABLE_BYTES, tail, 0, TABLE_BYTES) != -1) {
            throw new IOException("Windows Setup primary and backup GPT tables differ");
        }
        if (lastLba == LAST_LBA) {
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException absent) { throw new AssertionError(absent); }
            digest.update(prefix);
            digest.update(tail);
            if (FRESH_SHA.equals(HexFormat.of().formatHex(digest.digest()))) return 0;
        }

        byte[] primary = Arrays.copyOfRange(prefix, SECTOR, 2 * SECTOR);
        byte[] backup = Arrays.copyOfRange(tail, TABLE_BYTES, TABLE_BYTES + SECTOR);
        var mbr = littleEndian(prefix);
        if (prefix[450] != (byte) 0xee || mbr.getInt(454) != 1
                || Integer.toUnsignedLong(mbr.getInt(458)) != lastLba
                || prefix[510] != 0x55 || prefix[511] != (byte) 0xaa) {
            throw new IOException("Invalid Windows Setup protective MBR");
        }
        int tableCrc = crc(entries, entries.length);
        verifyHeader(primary, 1, lastLba, 2, lastUsable, tableCrc);
        verifyHeader(backup, lastLba, 1, lastLba - 32, lastUsable, tableCrc);
        if (Arrays.mismatch(primary, 56, 72, DISK_GUID, 0, 16) != -1
                || Arrays.mismatch(backup, 56, 72, DISK_GUID, 0, 16) != -1
                || Arrays.mismatch(entries, 0, 128, SOURCE_ENTRY, 0, 128) != -1) {
            throw new IOException("Windows Setup source partition or disk identity differs");
        }

        var table = littleEndian(entries);
        long previousEnd = TARGET_START - 1;
        long firstBasic = -1;
        boolean hasTarget = false;
        for (int offset = 128; offset < entries.length; offset += 128) {
            long typeLo = table.getLong(offset), typeHi = table.getLong(offset + 8);
            if (typeLo == 0 && typeHi == 0) continue;
            hasTarget = true;
            long start = table.getLong(offset + 32), end = table.getLong(offset + 40);
            if (start <= previousEnd || end < start || end > lastUsable) {
                throw new IOException("Windows Setup target partition escapes the approved space");
            }
            previousEnd = end;
            String type = HexFormat.of().formatHex(entries, offset, offset + 16);
            switch (type) {
                case BASIC_DATA -> { if (firstBasic < 0) firstBasic = start; }
                case MSR, RECOVERY -> { }
                default -> throw new IOException("Unexpected Windows Setup partition type");
            }
        }
        if (!hasTarget) {
            // Structurally valid fresh GPT for any supported disk size (only SOURCE_ENTRY present).
            for (int i = 128; i < entries.length; i++) {
                if (entries[i] != 0) throw new IOException("Unexpected first-boot GPT identity");
            }
            return 0;
        }
        return firstBasic;
    }

    private static void verifyHeader(byte[] sector, long self, long alternate, long entries,
                                     long lastUsable, int tableCrc) throws IOException {
        var header = littleEndian(sector);
        if (Arrays.mismatch(sector, 0, 8, GPT_SIGNATURE, 0, 8) != -1
                || header.getInt(12) != 92 || header.getLong(24) != self
                || header.getLong(32) != alternate || header.getLong(40) != 34
                || header.getLong(48) != lastUsable || header.getLong(72) != entries
                || header.getInt(80) != 128 || header.getInt(84) != 128
                || header.getInt(88) != tableCrc) {
            throw new IOException("Invalid Windows Setup GPT geometry");
        }
        int expected = header.getInt(16);
        header.putInt(16, 0);
        if (crc(sector, 92) != expected) throw new IOException("Invalid Windows Setup GPT checksum");
    }

    private static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int crc(byte[] bytes, int length) {
        CRC32 value = new CRC32();
        value.update(bytes, 0, length);
        return (int) value.getValue();
    }
}
