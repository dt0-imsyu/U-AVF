// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.components;

import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure-Java filesystem storage for modular components:
 * - Pre-flight disk space verification
 * - Strict SHA-256 verification before touching installed versions
 * - Safe archive extraction (`.zip`, `.tar.gz`, optional `.tar.zst`) with Zip-Slip protection
 * - Multi-version retention in `<id>/versions/<version>/` with instant activation & per-version deletion
 * - Full staging cleanup on cancellation or failure
 */
public final class ComponentStorage {
    public static final String META_FILE = "component-meta.json";
    public static final String ACTIVE_VERSION_FILE = "active-version.txt";
    public static final String PARTIAL_META_FILE = "download.meta.json";
    public static final long SAFETY_MARGIN_BYTES = 64L << 20; // 64 MiB reserve
    public static final int MAX_ARCHIVE_FILES = 4096;
    public static final long MAX_ARCHIVE_UNPACKED_BYTES = 2L << 30; // 2 GiB safety cap

    public static final class InsufficientSpaceException extends IOException {
        public final long requiredBytes;
        public final long availableBytes;

        public InsufficientSpaceException(long requiredBytes, long availableBytes) {
            super("Insufficient free disk space: need " + formatMiB(requiredBytes)
                    + ", available " + formatMiB(availableBytes));
            this.requiredBytes = requiredBytes;
            this.availableBytes = availableBytes;
        }
    }

    public static final class VerificationException extends IOException {
        public final String expectedSha256;
        public final String actualSha256;

        public VerificationException(String expected, String actual) {
            super("SHA-256 mismatch: expected " + expected + ", got " + actual);
            this.expectedSha256 = expected;
            this.actualSha256 = actual;
        }
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("Operation cancelled");
        }
    }

    public record InstalledMeta(
            String id,
            String version,
            String sha256,
            long unpackedBytes,
            long installedAtMs,
            String source
    ) {}

    public record SavedVersion(
            InstalledMeta meta,
            long diskBytes
    ) {}

    public record PartialDownload(
            String id,
            String version,
            String expectedSha256,
            long downloadedBytes,
            long totalBytes
    ) {
        public int percent() {
            if (totalBytes <= 0L || downloadedBytes <= 0L) return 0;
            return (int) Math.max(1L, Math.min(95L, (downloadedBytes * 95L) / totalBytes));
        }

        public boolean matches(String targetVersion, String targetSha256) {
            if (downloadedBytes <= 0L) return false;
            if (targetVersion != null && !targetVersion.isBlank() && !targetVersion.equals(version)) {
                return false;
            }
            if (targetSha256 != null && !targetSha256.isBlank()
                    && !expectedSha256.isBlank()
                    && !targetSha256.equalsIgnoreCase(expectedSha256)) {
                return false;
            }
            return true;
        }
    }

    public interface SpaceProvider {
        long usableSpaceBytes(File dir);
    }

    private final File rootDir;
    private final SpaceProvider spaceProvider;

    public ComponentStorage(File rootDir) {
        this(rootDir, File::getUsableSpace);
    }

    public ComponentStorage(File rootDir, SpaceProvider spaceProvider) {
        this.rootDir = rootDir;
        this.spaceProvider = spaceProvider;
    }

    public File rootDir() { return rootDir; }
    public File componentDir(String id) { return new File(rootDir, sanitizeId(id)); }
    public File versionsDir(String id) { return new File(componentDir(id), "versions"); }
    public File versionDir(String id, String version) { return new File(versionsDir(id), sanitizeVersion(version)); }
    public File activeVersionFile(String id) { return new File(componentDir(id), ACTIVE_VERSION_FILE); }
    public File currentDir(String id) { return new File(componentDir(id), "current"); }
    public File previousDir(String id) { return new File(componentDir(id), "previous"); }
    public File stagingDir(String id) { return new File(componentDir(id), "staging"); }
    public File partialArchiveFile(String id) { return new File(stagingDir(id), "download.part"); }
    public File partialMetaFile(String id) { return new File(stagingDir(id), PARTIAL_META_FILE); }

    public PartialDownload readPartialDownload(String id) {
        File part = partialArchiveFile(id);
        if (!part.isFile()) return null;
        long bytes = part.length();
        if (bytes <= 0L) return null;
        File mf = partialMetaFile(id);
        if (!mf.isFile()) return null;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(mf.toPath()), StandardCharsets.UTF_8));
            String ver = o.optString("version", "").trim();
            String sha = o.optString("expectedSha256", "").trim().toLowerCase(Locale.ROOT);
            long total = Math.max(bytes, o.optLong("totalBytes", 0L));
            return new PartialDownload(id, ver, sha, bytes, total);
        } catch (Exception ignored) {
            return null;
        }
    }

    public void writePartialDownloadMeta(String id, String version, String expectedSha256, long totalBytes)
            throws IOException {
        File stage = stagingDir(id);
        stage.mkdirs();
        try {
            JSONObject o = new JSONObject()
                    .put("id", id)
                    .put("version", version == null ? "" : version.trim())
                    .put("expectedSha256", expectedSha256 == null ? "" : expectedSha256.trim().toLowerCase(Locale.ROOT))
                    .put("totalBytes", Math.max(0L, totalBytes))
                    .put("updatedAtMs", System.currentTimeMillis());
            Files.write(partialMetaFile(id).toPath(), o.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Failed to write partial download metadata", e);
        }
    }

    /** Transparently migrates legacy `current/` + `previous/` layout into `versions/<ver>/` + `active-version.txt`. */
    private synchronized void migrateLegacyIfNeeded(String id) {
        File legacyCurr = currentDir(id);
        File legacyPrev = previousDir(id);
        if (!legacyCurr.isDirectory() && !legacyPrev.isDirectory()) return;
        File vRoot = versionsDir(id);
        vRoot.mkdirs();
        if (legacyCurr.isDirectory()) {
            InstalledMeta m = readMeta(legacyCurr);
            String ver = (m != null && !m.version().isEmpty()) ? m.version() : "legacy";
            File dst = versionDir(id, ver);
            if (!dst.exists()) {
                try {
                    moveDir(legacyCurr, dst);
                    writeActiveVersion(id, ver);
                } catch (IOException ignored) {}
            } else {
                deleteTreeQuietly(legacyCurr);
            }
        }
        if (legacyPrev.isDirectory()) {
            InstalledMeta m = readMeta(legacyPrev);
            String ver = (m != null && !m.version().isEmpty()) ? m.version() : "legacy-prev";
            File dst = versionDir(id, ver);
            if (!dst.exists()) {
                try { moveDir(legacyPrev, dst); } catch (IOException ignored) {}
            } else {
                deleteTreeQuietly(legacyPrev);
            }
        }
    }

    public String readActiveVersion(String id) {
        migrateLegacyIfNeeded(id);
        File f = activeVersionFile(id);
        if (!f.isFile()) return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return "";
        }
    }

    private void writeActiveVersion(String id, String version) throws IOException {
        File comp = componentDir(id);
        comp.mkdirs();
        File f = activeVersionFile(id);
        if (version == null || version.isBlank()) {
            Files.deleteIfExists(f.toPath());
        } else {
            Files.write(f.toPath(), version.trim().getBytes(StandardCharsets.UTF_8));
        }
    }

    public File activeDir(String id) {
        String activeVer = readActiveVersion(id);
        if (activeVer.isEmpty()) return null;
        File dir = versionDir(id, activeVer);
        return dir.isDirectory() ? dir : null;
    }

    public long availableSpaceBytes() {
        rootDir.mkdirs();
        return Math.max(0L, spaceProvider.usableSpaceBytes(rootDir));
    }

    public void requireSpace(long archiveBytes, long unpackedBytes) throws InsufficientSpaceException {
        long required = Math.max(0L, archiveBytes) + Math.max(0L, unpackedBytes) + SAFETY_MARGIN_BYTES;
        long available = availableSpaceBytes();
        if (available < required) {
            throw new InsufficientSpaceException(required, available);
        }
    }

    public InstalledMeta readInstalled(String id) {
        File dir = activeDir(id);
        return dir != null ? readMeta(dir) : null;
    }

    /** Returns all locally saved versions for `id`, sorted newest-first. */
    public List<SavedVersion> listInstalledVersions(String id) {
        migrateLegacyIfNeeded(id);
        File vRoot = versionsDir(id);
        if (!vRoot.isDirectory()) return Collections.emptyList();
        File[] dirs = vRoot.listFiles();
        if (dirs == null || dirs.length == 0) return Collections.emptyList();
        List<SavedVersion> out = new ArrayList<>();
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            InstalledMeta m = readMeta(d);
            if (m != null) {
                out.add(new SavedVersion(m, dirSize(d)));
            }
        }
        out.sort((a, b) -> ComponentCatalog.compareVersions(b.meta().version(), a.meta().version()));
        return Collections.unmodifiableList(out);
    }

    /** Returns the newest saved version other than the currently active one (for quick rollback). */
    public InstalledMeta readPrevious(String id) {
        String activeVer = readActiveVersion(id);
        for (SavedVersion sv : listInstalledVersions(id)) {
            if (!sv.meta().version().equals(activeVer)) {
                return sv.meta();
            }
        }
        return null;
    }

    public boolean hasPrevious(String id) {
        return readPrevious(id) != null;
    }

    /** Total bytes occupied by all saved component versions across every component. */
    public long totalUsedBytes() {
        if (!rootDir.isDirectory()) return 0L;
        long total = 0L;
        File[] children = rootDir.listFiles();
        if (children == null) return 0L;
        for (File c : children) {
            if (!c.isDirectory()) continue;
            total += dirSize(new File(c, "versions"));
            total += dirSize(new File(c, "current"));
            total += dirSize(new File(c, "previous"));
        }
        return total;
    }

    public long componentUsedBytes(String id) {
        migrateLegacyIfNeeded(id);
        return dirSize(versionsDir(id));
    }

    public long versionUsedBytes(String id, String version) {
        migrateLegacyIfNeeded(id);
        return dirSize(versionDir(id, version));
    }

    /**
     * Verifies `archiveFile` SHA-256 (when `expectedSha256` is non-empty), extracts into
     * `staging/unpack-tmp/`, and atomically promotes it to `current/` while preserving the
     * previous `current/` in `previous/`.
     */
    public InstalledMeta verifyAndInstallArchive(
            String id,
            String version,
            File archiveFile,
            String expectedSha256,
            long expectedUnpackedBytes,
            String source,
            AtomicBoolean cancelled,
            Runnable onStageExtracting
    ) throws IOException {
        checkCancelled(cancelled);
        if (archiveFile == null || !archiveFile.isFile() || archiveFile.length() == 0) {
            throw new IOException("Archive file is missing or empty");
        }
        long archiveSize = archiveFile.length();
        long estUnpacked = expectedUnpackedBytes > 0 ? expectedUnpackedBytes : archiveSize;
        long available = availableSpaceBytes();
        long needForExtract = estUnpacked + SAFETY_MARGIN_BYTES;
        if (available < needForExtract) {
            throw new InsufficientSpaceException(needForExtract, available);
        }

        // 1. Strict SHA-256 check BEFORE touching any installed files.
        // Remote manifests MUST supply a valid 64-hex SHA-256 (blank checksum is rejected).
        String actualSha = computeSha256(archiveFile, cancelled);
        checkCancelled(cancelled);
        boolean requireSha = !"local-import".equals(source);
        String trimmedExpected = expectedSha256 == null ? "" : expectedSha256.trim();
        if (requireSha && !trimmedExpected.matches("[A-Fa-f0-9]{64}")) {
            throw new VerificationException("<missing-or-invalid-sha256>", actualSha);
        }
        if (!trimmedExpected.isEmpty() && !trimmedExpected.equalsIgnoreCase(actualSha)) {
            deleteQuietly(archiveFile);
            throw new VerificationException(trimmedExpected.toLowerCase(Locale.ROOT), actualSha);
        }

        // 2. Extract into isolated staging/unpack-tmp/
        if (onStageExtracting != null) onStageExtracting.run();
        File stage = stagingDir(id);
        File unpackDir = new File(stage, "unpack-tmp-" + System.nanoTime());
        if (!unpackDir.mkdirs()) {
            throw new IOException("Cannot create temporary unpack directory: " + unpackDir);
        }
        try {
            long unpackedBytes = extractArchive(archiveFile, unpackDir, cancelled);
            checkCancelled(cancelled);

            // Reconstruct content-addressed deduplicated images (e.g., Ubuntu 128 MiB boot prefixes)
            // and verify every assembled image's exact SHA-256 before promoting.
            if (DedupImageAssembler.hasDedupManifest(unpackDir)) {
                DedupImageAssembler.assembleAll(unpackDir, cancelled);
                checkCancelled(cancelled);
                unpackedBytes = dirSize(unpackDir);
            }

            // Preserve version from embedded component-meta.json if caller passed blank version.
            String resolvedVersion = (version != null && !version.isBlank()) ? version.trim() : "local";
            InstalledMeta embedded = readMeta(unpackDir);
            if (embedded != null && (version == null || version.isBlank()) && !embedded.version().isEmpty()) {
                resolvedVersion = embedded.version();
            }

            InstalledMeta meta = new InstalledMeta(
                    id, resolvedVersion, actualSha, unpackedBytes, System.currentTimeMillis(), source
            );
            writeMeta(unpackDir, meta);

            // 3. Atomic install into `versions/<resolvedVersion>/` (preserving all other saved versions!)
            //    and mark this version active.
            promoteStagedVersion(id, resolvedVersion, unpackDir);
            cleanStaging(id);
            return meta;
        } catch (IOException | RuntimeException error) {
            deleteTreeQuietly(unpackDir);
            if (error instanceof CancelledException) {
                cleanStaging(id);
            }
            throw error;
        }
    }

    /**
     * Peek inside a local `.zip` or `.tar.gz` archive to read embedded `component-meta.json`
     * so offline SAF import can identify the component ID and version automatically.
     */
    public static InstalledMeta peekArchiveMeta(File archiveFile) {
        if (archiveFile == null || !archiveFile.isFile()) return null;
        try {
            if (isZip(archiveFile)) {
                try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(archiveFile)))) {
                    for (ZipEntry e = zin.getNextEntry(); e != null; e = zin.getNextEntry()) {
                        String name = normalizeEntryName(e.getName());
                        if (META_FILE.equals(name)) {
                            byte[] bytes = readBounded(zin, 32768);
                            return parseMetaJson(new String(bytes, StandardCharsets.UTF_8));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    /** Switches the active version instantaneously to an already-saved version on disk. */
    public synchronized InstalledMeta activateVersion(String id, String version) throws IOException {
        migrateLegacyIfNeeded(id);
        if (version == null || version.isBlank()) return null;
        File dir = versionDir(id, version);
        InstalledMeta meta = readMeta(dir);
        if (meta == null) return null;
        writeActiveVersion(id, meta.version());
        return meta;
    }

    /** Switches a bundled component back to its built-in APK version while keeping saved versions on disk. */
    public synchronized void activateBundled(String id) throws IOException {
        migrateLegacyIfNeeded(id);
        writeActiveVersion(id, "");
    }

    /**
     * Rolls back `id` to the newest other saved version on disk (without deleting the current one).
     * Returns the restored `InstalledMeta`, or `null` if no other saved version existed.
     */
    public synchronized InstalledMeta rollbackToPrevious(String id) throws IOException {
        InstalledMeta prevMeta = readPrevious(id);
        if (prevMeta == null) return null;
        writeActiveVersion(id, prevMeta.version());
        return prevMeta;
    }

    /**
     * Deletes a single saved version to reclaim disk space.
     * If that version was active, falls back to built-in (when `hasBundledFallback`) or the newest
     * remaining saved version, or clears active if none remain.
     */
    public synchronized boolean removeVersion(String id, String version, boolean hasBundledFallback) {
        migrateLegacyIfNeeded(id);
        if (version == null || version.isBlank()) return false;
        File dir = versionDir(id, version);
        if (!dir.exists()) return false;
        String activeVer = readActiveVersion(id);
        deleteTreeQuietly(dir);
        if (version.trim().equals(activeVer)) {
            try {
                if (hasBundledFallback) {
                    writeActiveVersion(id, "");
                } else {
                    List<SavedVersion> remaining = listInstalledVersions(id);
                    if (!remaining.isEmpty()) {
                        writeActiveVersion(id, remaining.get(0).meta().version());
                    } else {
                        writeActiveVersion(id, "");
                    }
                }
            } catch (IOException ignored) {}
        }
        return true;
    }

    /** Removes all saved versions, active pointer, and staging files for `id`. */
    public synchronized void remove(String id) {
        deleteTreeQuietly(versionsDir(id));
        deleteTreeQuietly(currentDir(id));
        deleteTreeQuietly(previousDir(id));
        deleteTreeQuietly(stagingDir(id));
        deleteQuietly(activeVersionFile(id));
    }

    /** Switches a bundled component back to its built-in APK version (preserving saved versions unless deleted). */
    public synchronized void removeOverrideKeepBundled(String id) {
        try {
            activateBundled(id);
        } catch (IOException ignored) {
            deleteQuietly(activeVersionFile(id));
        }
        deleteTreeQuietly(stagingDir(id));
    }

    public void cleanStaging(String id) {
        deleteTreeQuietly(stagingDir(id));
    }

    /** Resolves an installed relative asset file inside any component's active version directory. */
    public File resolveInstalledAsset(String assetPath) {
        if (assetPath == null || assetPath.isEmpty() || !rootDir.isDirectory()) return null;
        String norm = normalizeEntryName(assetPath);
        if (norm == null) return null;
        for (String id : ComponentCatalog.ORDERED_IDS) {
            File active = activeDir(id);
            if (active == null) continue;
            File candidate = new File(active, norm);
            if (candidate.isFile()) return candidate;
        }
        return null;
    }

    /** Lists filenames inside `dirPath` across all installed components' active version directories. */
    public java.util.Set<String> listInstalledAssets(String dirPath) {
        var names = new java.util.LinkedHashSet<String>();
        if (!rootDir.isDirectory()) return names;
        String norm = (dirPath == null || dirPath.isEmpty()) ? "" : normalizeEntryName(dirPath);
        if (norm == null) return names;
        for (String id : ComponentCatalog.ORDERED_IDS) {
            File active = activeDir(id);
            if (active == null) continue;
            File dir = norm.isEmpty() ? active : new File(active, norm);
            if (dir.isDirectory()) {
                String[] list = dir.list();
                if (list != null) {
                    for (String n : list) {
                        if (!META_FILE.equals(n)) names.add(n);
                    }
                }
            }
        }
        return names;
    }

    private synchronized void promoteStagedVersion(String id, String version, File unpackDir) throws IOException {
        migrateLegacyIfNeeded(id);
        File vRoot = versionsDir(id);
        vRoot.mkdirs();
        File target = versionDir(id, version);
        File oldSameVer = new File(componentDir(id), "ver-trash-" + System.nanoTime());

        if (target.exists()) {
            moveDir(target, oldSameVer);
        }
        try {
            moveDir(unpackDir, target);
            writeActiveVersion(id, version);
            deleteTreeQuietly(oldSameVer);
        } catch (IOException error) {
            if (oldSameVer.exists() && !target.exists()) {
                try { moveDir(oldSameVer, target); } catch (IOException ignored) {}
            }
            throw error;
        }
    }

    private static void moveDir(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static String computeSha256(File file, AtomicBoolean cancelled) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 18]; // 256 KiB buffer
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                for (int n; (n = in.read(buf)) != -1;) {
                    checkCancelled(cancelled);
                    md.update(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(md.digest()).toLowerCase(Locale.ROOT);
        } catch (CancelledException c) {
            throw c;
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("SHA-256 computation failed", e);
        }
    }

    private static long extractArchive(File archive, File targetDir, AtomicBoolean cancelled) throws IOException {
        return extractArchive(archive, targetDir, cancelled, MAX_ARCHIVE_FILES, MAX_ARCHIVE_UNPACKED_BYTES);
    }

    static long extractArchive(File archive, File targetDir, AtomicBoolean cancelled,
                               int maxFiles, long maxUnpackedBytes) throws IOException {
        if (isZip(archive)) {
            return extractZip(archive, targetDir, cancelled, maxFiles, maxUnpackedBytes);
        }
        if (isGzip(archive)) {
            try (InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
                return extractTarStream(in, targetDir, cancelled, maxFiles, maxUnpackedBytes);
            }
        }
        if (isZstd(archive)) {
            // Optional ZstdInputStream if bundled via reflection
            try {
                Class<?> zstdClass = Class.forName("com.github.luben.zstd.ZstdInputStream");
                try (InputStream raw = new BufferedInputStream(new FileInputStream(archive));
                     InputStream zin = (InputStream) zstdClass.getConstructor(InputStream.class).newInstance(raw)) {
                    return extractTarStream(zin, targetDir, cancelled, maxFiles, maxUnpackedBytes);
                }
            } catch (ClassNotFoundException missing) {
                throw new IOException("Zstd (.tar.zst) archive support is not bundled; please use a .zip or .tar.gz component package.");
            } catch (IOException io) {
                throw io;
            } catch (Exception err) {
                throw new IOException("Failed to read .tar.zst archive: " + err.getMessage(), err);
            }
        }
        throw new IOException("Unsupported component archive format (expected .zip or .tar.gz)");
    }

    private static long extractZip(File archive, File targetDir, AtomicBoolean cancelled,
                                   int maxFiles, long maxUnpackedBytes) throws IOException {
        Path rootCanonical = targetDir.toPath().toAbsolutePath().normalize();
        long totalBytes = 0L;
        int entryCount = 0;
        byte[] buf = new byte[1 << 17];
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            for (ZipEntry entry = zin.getNextEntry(); entry != null; entry = zin.getNextEntry()) {
                checkCancelled(cancelled);
                if (++entryCount > maxFiles) {
                    throw new IOException("Archive entry count exceeded safety limit (" + maxFiles + ")");
                }
                String name = normalizeEntryName(entry.getName());
                if (name == null || name.isEmpty()) continue;
                Path outPath = rootCanonical.resolve(name).normalize();
                if (!outPath.startsWith(rootCanonical)) {
                    throw new IOException("Rejected unsafe archive entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(outPath);
                } else {
                    Files.createDirectories(outPath.getParent());
                    try (FileOutputStream out = new FileOutputStream(outPath.toFile())) {
                        for (int n; (n = zin.read(buf)) != -1;) {
                            checkCancelled(cancelled);
                            totalBytes += n;
                            if (totalBytes > maxUnpackedBytes) {
                                throw new IOException("Archive unpacked size exceeded safety limit ("
                                        + formatMiB(maxUnpackedBytes) + ")");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                }
                zin.closeEntry();
            }
        }
        return totalBytes;
    }

    /** Minimal POSIX/USTAR tar extractor for `.tar.gz` / `.tar.zst` imports. */
    private static long extractTarStream(InputStream in, File targetDir, AtomicBoolean cancelled,
                                         int maxFiles, long maxUnpackedBytes) throws IOException {
        Path rootCanonical = targetDir.toPath().toAbsolutePath().normalize();
        byte[] header = new byte[512];
        byte[] buf = new byte[1 << 16];
        long totalBytes = 0L;
        int entryCount = 0;
        while (true) {
            checkCancelled(cancelled);
            int got = readFullyOrEof(in, header);
            if (got < 512 || isAllZero(header)) break;
            if (++entryCount > maxFiles) {
                throw new IOException("Archive entry count exceeded safety limit (" + maxFiles + ")");
            }
            String rawName = readTarString(header, 0, 100);
            String prefix = readTarString(header, 345, 155);
            String fullName = prefix.isEmpty() ? rawName : prefix + "/" + rawName;
            long size = parseOctal(header, 124, 12);
            if (size < 0 || size > maxUnpackedBytes) {
                throw new IOException("Tar entry size exceeded safety limit: " + fullName);
            }
            byte typeFlag = header[156];
            String name = normalizeEntryName(fullName);
            boolean isDir = typeFlag == '5' || fullName.endsWith("/");
            if (name != null && !name.isEmpty()) {
                Path outPath = rootCanonical.resolve(name).normalize();
                if (!outPath.startsWith(rootCanonical)) {
                    throw new IOException("Rejected unsafe tar entry: " + fullName);
                }
                if (isDir) {
                    Files.createDirectories(outPath);
                } else if (typeFlag == 0 || typeFlag == '0') {
                    Files.createDirectories(outPath.getParent());
                    long remaining = size;
                    try (FileOutputStream out = new FileOutputStream(outPath.toFile())) {
                        while (remaining > 0) {
                            checkCancelled(cancelled);
                            int want = (int) Math.min(buf.length, remaining);
                            int n = in.read(buf, 0, want);
                            if (n <= 0) throw new IOException("Unexpected EOF in tar entry: " + fullName);
                            totalBytes += n;
                            if (totalBytes > maxUnpackedBytes) {
                                throw new IOException("Archive unpacked size exceeded safety limit ("
                                        + formatMiB(maxUnpackedBytes) + ")");
                            }
                            out.write(buf, 0, n);
                            remaining -= n;
                        }
                    }
                } else {
                    skipExact(in, size, cancelled);
                }
            } else {
                skipExact(in, size, cancelled);
            }
            long pad = (512 - (size % 512)) % 512;
            if (pad > 0) skipExact(in, pad, cancelled);
        }
        return totalBytes;
    }

    private static int readFullyOrEof(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) return off;
            off += n;
        }
        return off;
    }

    private static void skipExact(InputStream in, long bytes, AtomicBoolean cancelled) throws IOException {
        byte[] tmp = new byte[4096];
        long left = bytes;
        while (left > 0) {
            checkCancelled(cancelled);
            int n = in.read(tmp, 0, (int) Math.min(tmp.length, left));
            if (n <= 0) throw new IOException("Unexpected EOF while skipping tar bytes");
            left -= n;
        }
    }

    private static boolean isAllZero(byte[] block) {
        for (byte b : block) if (b != 0) return false;
        return true;
    }

    private static String readTarString(byte[] h, int off, int len) {
        int end = off;
        while (end < off + len && h[end] != 0) end++;
        return new String(h, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private static long parseOctal(byte[] h, int off, int len) {
        String s = readTarString(h, off, len).trim();
        if (s.isEmpty()) return 0L;
        return Long.parseLong(s, 8);
    }

    private static boolean isZip(File f) throws IOException { return hasMagic(f, 0x50, 0x4B); }
    private static boolean isGzip(File f) throws IOException { return hasMagic(f, 0x1F, 0x8B); }
    private static boolean isZstd(File f) throws IOException { return hasMagic(f, 0x28, 0xB5, 0x2F, 0xFD); }

    private static boolean hasMagic(File f, int... expected) throws IOException {
        byte[] head = new byte[expected.length];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(head) < expected.length) return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((head[i] & 0xff) != expected[i]) return false;
        }
        return true;
    }

    static String normalizeEntryName(String raw) {
        if (raw == null) return null;
        String s = raw.replace('\\', '/').trim();
        while (s.startsWith("/")) s = s.substring(1);
        while (s.startsWith("./")) s = s.substring(2);
        if (s.isEmpty() || s.equals(".") || s.contains("..")) return null;
        return s;
    }

    private static String sanitizeId(String id) {
        return id.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String sanitizeVersion(String version) {
        String s = version == null ? "" : version.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        return s.isEmpty() ? "local" : s;
    }

    private static InstalledMeta readMeta(File dir) {
        File metaFile = new File(dir, META_FILE);
        if (!metaFile.isFile()) return null;
        try {
            String text = new String(Files.readAllBytes(metaFile.toPath()), StandardCharsets.UTF_8);
            return parseMetaJson(text);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static InstalledMeta parseMetaJson(String text) {
        try {
            JSONObject o = new JSONObject(text);
            String id = o.optString("id", "").trim();
            String ver = o.optString("version", "").trim();
            if (id.isEmpty() || ver.isEmpty()) return null;
            return new InstalledMeta(
                    id,
                    ver,
                    o.optString("sha256", ""),
                    o.optLong("unpackedBytes", 0L),
                    o.optLong("installedAtMs", 0L),
                    o.optString("source", "remote")
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeMeta(File dir, InstalledMeta meta) throws IOException {
        try {
            JSONObject o = new JSONObject()
                    .put("id", meta.id())
                    .put("version", meta.version())
                    .put("sha256", meta.sha256())
                    .put("unpackedBytes", meta.unpackedBytes())
                    .put("installedAtMs", meta.installedAtMs())
                    .put("source", meta.source());
            Files.write(new File(dir, META_FILE).toPath(), o.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Failed to write component metadata", e);
        }
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        for (int n; (n = in.read(buf)) != -1;) {
            total += n;
            if (total > maxBytes) throw new IOException("Metadata entry exceeds limit");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled != null && cancelled.get()) throw new CancelledException();
    }

    private static long dirSize(File dir) {
        if (dir == null || !dir.isDirectory()) return 0L;
        long total = 0L;
        try (var stream = Files.walk(dir.toPath())) {
            total = stream.filter(Files::isRegularFile).mapToLong(p -> {
                try { return Files.size(p); } catch (IOException ignored) { return 0L; }
            }).sum();
        } catch (IOException ignored) {}
        return total;
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            try { Files.deleteIfExists(f.toPath()); } catch (IOException ignored) {}
        }
    }

    static void deleteTreeQuietly(File dir) {
        if (dir == null || !dir.exists()) return;
        try (var stream = Files.walk(dir.toPath())) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    static String formatMiB(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
