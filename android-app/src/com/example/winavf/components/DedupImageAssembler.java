// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.components;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reconstructs bit-exact `.img` files on device from a content-addressed 512-byte sector pool
 * (`dedup/manifest.json` + `dedup/pool.bin` + `dedup/<name>.idx`) and verifies every output
 * image's exact size and SHA-256 before removing the temporary `dedup/` directory.
 */
public final class DedupImageAssembler {
    public static final String DEDUP_DIR = "dedup";
    public static final String MANIFEST_REL = "dedup/manifest.json";
    public static final String FORMAT_V1 = "uavf-sector-dedup-v1";
    private static final int COPY_BUFFER_BYTES = 256 * 1024;

    private DedupImageAssembler() {}

    public static boolean hasDedupManifest(File unpackDir) {
        return new File(unpackDir, MANIFEST_REL).isFile();
    }

    /**
     * Assembles all images declared in `unpackDir/dedup/manifest.json` into `unpackDir`,
     * verifies each image's exact byte length and SHA-256, and cleans up `unpackDir/dedup/`.
     *
     * @return total bytes of all assembled image files
     */
    public static long assembleAll(File unpackDir, AtomicBoolean cancelled) throws IOException {
        File manifestFile = new File(unpackDir, MANIFEST_REL);
        if (!manifestFile.isFile()) return 0L;

        Path rootCanonical = unpackDir.toPath().toAbsolutePath().normalize();
        JSONObject root;
        try {
            root = new JSONObject(new String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8));
        } catch (Exception err) {
            throw new IOException("Invalid dedup/manifest.json: " + err.getMessage(), err);
        }

        String format = root.optString("format", "");
        if (!FORMAT_V1.equals(format)) {
            throw new IOException("Unsupported dedup manifest format: " + format);
        }
        int sectorBytes = root.optInt("sectorBytes", 512);
        if (sectorBytes <= 0 || (sectorBytes & (sectorBytes - 1)) != 0 || sectorBytes > COPY_BUFFER_BYTES) {
            throw new IOException("Invalid dedup sectorBytes: " + sectorBytes);
        }
        String poolRel = ComponentStorage.normalizeEntryName(root.optString("poolFile", "dedup/pool.bin"));
        if (poolRel == null) throw new IOException("Invalid dedup poolFile path");
        Path poolPath = rootCanonical.resolve(poolRel).normalize();
        if (!poolPath.startsWith(rootCanonical) || !Files.isRegularFile(poolPath)) {
            throw new IOException("Missing dedup pool file: " + poolRel);
        }

        JSONArray images = root.optJSONArray("images");
        if (images == null || images.length() == 0) {
            throw new IOException("dedup/manifest.json contains no images");
        }

        byte[] copyBuf = new byte[COPY_BUFFER_BYTES];
        byte[] zeroBuf = new byte[COPY_BUFFER_BYTES];
        long totalAssembled = 0L;

        try (RandomAccessFile pool = new RandomAccessFile(poolPath.toFile(), "r")) {
            long poolLength = pool.length();
            for (int i = 0; i < images.length(); i++) {
                checkCancelled(cancelled);
                JSONObject img = images.optJSONObject(i);
                if (img == null) throw new IOException("Null image entry at index " + i);

                String name = ComponentStorage.normalizeEntryName(img.optString("name", ""));
                String indexRel = ComponentStorage.normalizeEntryName(img.optString("indexFile", ""));
                long expectedSize = img.optLong("sizeBytes", -1L);
                String expectedSha = img.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
                if (name == null || indexRel == null || expectedSize <= 0L || !expectedSha.matches("[a-f0-9]{64}")) {
                    throw new IOException("Invalid dedup image descriptor at index " + i);
                }

                Path outPath = rootCanonical.resolve(name).normalize();
                Path idxPath = rootCanonical.resolve(indexRel).normalize();
                if (!outPath.startsWith(rootCanonical) || !idxPath.startsWith(rootCanonical) || !Files.isRegularFile(idxPath)) {
                    throw new IOException("Invalid or missing dedup index for " + name);
                }

                long written = assembleOne(
                        pool, poolLength, idxPath.toFile(), outPath.toFile(),
                        sectorBytes, expectedSize, expectedSha, copyBuf, zeroBuf, cancelled
                );
                totalAssembled += written;
            }
        }

        // Remove temporary dedup pool and indices once every assembled image passed SHA-256 verification.
        ComponentStorage.deleteTreeQuietly(new File(unpackDir, DEDUP_DIR));
        return totalAssembled;
    }

    private static long assembleOne(
            RandomAccessFile pool,
            long poolLength,
            File indexFile,
            File outFile,
            int sectorBytes,
            long expectedSize,
            String expectedSha,
            byte[] copyBuf,
            byte[] zeroBuf,
            AtomicBoolean cancelled
    ) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }

        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        long written = 0L;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(indexFile), 65536));
             FileOutputStream out = new FileOutputStream(outFile)) {
            while (true) {
                checkCancelled(cancelled);
                int startPoolIdx;
                try {
                    startPoolIdx = in.readInt();
                } catch (EOFException eof) {
                    break;
                }
                int runSectors = in.readInt();
                if (runSectors <= 0) {
                    throw new IOException("Corrupt dedup run length " + runSectors + " for " + outFile.getName());
                }
                long runBytes = (long) runSectors * sectorBytes;
                if (written + runBytes > expectedSize) {
                    throw new IOException("Dedup output exceeds expectedSize for " + outFile.getName());
                }

                if (startPoolIdx == 0) {
                    long left = runBytes;
                    while (left > 0) {
                        checkCancelled(cancelled);
                        int chunk = (int) Math.min(zeroBuf.length, left);
                        out.write(zeroBuf, 0, chunk);
                        md.update(zeroBuf, 0, chunk);
                        written += chunk;
                        left -= chunk;
                    }
                } else {
                    if (startPoolIdx < 0) {
                        throw new IOException("Negative pool index " + startPoolIdx + " for " + outFile.getName());
                    }
                    long poolOff = (startPoolIdx - 1L) * sectorBytes;
                    if (poolOff + runBytes > poolLength) {
                        throw new IOException("Pool read out of bounds for " + outFile.getName());
                    }
                    pool.seek(poolOff);
                    long left = runBytes;
                    while (left > 0) {
                        checkCancelled(cancelled);
                        int chunk = (int) Math.min(copyBuf.length, left);
                        pool.readFully(copyBuf, 0, chunk);
                        out.write(copyBuf, 0, chunk);
                        md.update(copyBuf, 0, chunk);
                        written += chunk;
                        left -= chunk;
                    }
                }
            }
            out.getFD().sync();
        }

        if (written != expectedSize) {
            throw new IOException("Assembled size mismatch for " + outFile.getName()
                    + ": expected " + expectedSize + ", got " + written);
        }
        String actualSha = HexFormat.of().formatHex(md.digest()).toLowerCase(Locale.ROOT);
        if (!expectedSha.equals(actualSha)) {
            throw new ComponentStorage.VerificationException(expectedSha, actualSha);
        }
        return written;
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws ComponentStorage.CancelledException {
        if (cancelled != null && cancelled.get()) throw new ComponentStorage.CancelledException();
    }
}
