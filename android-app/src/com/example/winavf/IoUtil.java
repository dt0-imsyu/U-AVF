// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Small stream and file helpers used by the media and probe paths.
 *
 * Extracted from MainActivity. Every method is stateless; the waiting helpers
 * take the monitor object explicitly so callers keep control of their own
 * locking.
 */
final class IoUtil {
    private static final int TEXT_PROBE_BYTES = 128;

    private IoUtil() {}

    static String formatBytes(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.0f GB", bytes / (double) (1L << 30));
    }

    static String rootMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getClass().getSimpleName() + ": " + error.getMessage();
    }

    /** True when {@code target} really sits inside {@code root}, after resolving symlinks. */
    static boolean isInside(File root, File target) throws IOException {
        String base = root.getCanonicalPath() + File.separator;
        return target.getCanonicalPath().startsWith(base);
    }

    /**
     * Deletes a file or directory tree without following symlinks.
     *
     * Workspace removal used to delete only the named disk file, which left the
     * sibling staging directories behind: {@code linux-persistent-payload} holds a
     * 128 MiB platform prefix, an ESP backup of the same size and the boot wrapper,
     * and {@code linux-persistent} keeps the growth journal. Android does not
     * reclaim that space until the application data is cleared, so the workspace
     * appeared to keep its size after deletion.
     *
     * Returns the number of bytes released. Missing paths are not an error.
     */
    static long deleteTree(File root, File target) throws IOException {
        if (!isInside(root, target)) {
            throw new SecurityException("Refusing to delete outside the app-private workspace: " + target);
        }
        return deleteTreeUnchecked(target, new java.util.HashSet<>());
    }

    private static long deleteTreeUnchecked(File target, java.util.Set<String> visited) throws IOException {
        if (Files.isSymbolicLink(target.toPath())) {
            Files.deleteIfExists(target.toPath());
            return 0L;
        }
        if (!target.exists()) return 0L;
        File canonical = target.getCanonicalFile();
        if (!visited.add(canonical.getPath())) return 0L;
        long released = 0L;
        File[] children = target.listFiles();
        if (children != null) {
            for (File child : children) released += deleteTreeUnchecked(child, visited);
        }
        long length = target.length();
        if (target.isDirectory()) {
            String[] remaining = target.list();
            if (remaining != null && remaining.length > 0) {
                throw new IOException("Could not empty the workspace directory: " + remaining.length + " entries left");
            }
            if (!target.delete()) throw new IOException("Could not delete the workspace directory: " + target.getName());
        } else {
            if (length >= (1L << 20)) {
                truncateQuietly(target.toPath());
            }
            if (!target.delete()) throw new IOException("Could not delete the workspace file: " + target.getName());
            released += length;
        }
        return released;
    }

    /**
     * Truncates a regular file to 0 bytes before deleting it so the filesystem reclaims all
     * data blocks immediately even if an external process or GC-pending FD still references the inode.
     */
    static void truncateAndDelete(Path path) throws IOException {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            truncateQuietly(path);
        }
        Files.deleteIfExists(path);
    }

    private static void truncateQuietly(Path path) {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.WRITE)) {
            ch.truncate(0L);
            ch.force(false);
        } catch (IOException | RuntimeException ignored) {
            // Fall through to normal unlink if read-only or already removed.
        }
    }

    static void publishFile(File staging, File target) throws IOException {
        try {
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException error) {
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Reads exactly {@code length} bytes or fails; a short read is never silent. */
    static byte[] readExactly(InputStream input, int length) throws IOException {
        byte[] buffer = new byte[length];
        for (int read = 0; read < length; ) {
            int count = input.read(buffer, read, length - read);
            if (count < 0) throw new EOFException("short bridge capability token");
            read += count;
        }
        return buffer;
    }

    /** Fills {@code target} completely from {@code input}; a short read is never silent. */
    static void readExactly(InputStream input, byte[] target) throws IOException {
        for (int read = 0; read < target.length; ) {
            int count = input.read(target, read, target.length - read);
            if (count < 0) throw new IllegalStateException("short guest PCM header");
            read += count;
        }
    }

    /** Reads the head of a small text file, or the empty string when unreadable. */
    static String readText(File file) {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) Math.min(file.length(), TEXT_PROBE_BYTES)];
            int count = input.read(buffer);
            return count > 0 ? new String(buffer, 0, count, StandardCharsets.US_ASCII) : "";
        } catch (IOException | RuntimeException unreadable) {
            return "";
        }
    }

    static void writeText(File file, String text) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file, false)) {
            output.write(text.getBytes(StandardCharsets.US_ASCII));
        }
    }

    /** Reads up to {@code maximumBytes} from the end of a file as UTF-8. */
    static String readTail(File file, int maximumBytes) {
        if (!file.isFile()) return "";
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long from = Math.max(0L, input.length() - (long) maximumBytes);
            input.seek(from);
            byte[] buffer = new byte[(int) (input.length() - from)];
            input.readFully(buffer);
            return new String(buffer, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unreadable) {
            return "";
        }
    }

    /**
     * Waits until the collected bytes contain {@code expected}.
     *
     * @return the offset of the match, or -1 on timeout
     */
    static int waitForBytes(ByteArrayOutputStream collected, Object monitor,
                            byte[] expected, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        synchronized (monitor) {
            while (true) {
                byte[] data = collected.toByteArray();
                int found = indexOf(data, expected);
                if (found >= 0) return found;
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) return -1;
                monitor.wait(remaining);
            }
        }
    }

    /** Waits until at least {@code length} bytes have been collected. */
    static boolean waitForLength(ByteArrayOutputStream collected, Object monitor,
                                 int length, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        synchronized (monitor) {
            while (collected.size() < length) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) return false;
                monitor.wait(remaining);
            }
            return true;
        }
    }

    static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException | RuntimeException ignored) {
            // Best effort only: the caller is already tearing the session down.
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        if (needle.length == 0) return 0;
        for (int at = 0; at <= haystack.length - needle.length; at++) {
            int offset = 0;
            while (offset < needle.length && haystack[at + offset] == needle[offset]) offset++;
            if (offset == needle.length) return at;
        }
        return -1;
    }
}
