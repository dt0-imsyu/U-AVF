// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns display connection epochs and the ordered UIN1 writer for one viewport. */
final class DisplayConnection implements AutoCloseable {
    private static final byte[] MAGIC = {'U', 'I', 'N', '1'};
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Object batchLock = new Object();
    private final java.util.ArrayDeque<byte[]> pendingInput = new java.util.ArrayDeque<>(64);
    private boolean batchScheduled;
    private final byte[] batchWire = new byte[64 * 16];
    private final java.util.concurrent.atomic.AtomicInteger inputSeq = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long lastMoveTraceNs;
    private int epoch;
    private boolean closed;
    private ParcelFileDescriptor rawSocket;
    private volatile OutputStream input;

    synchronized int begin() {
        ++epoch;
        input = null;
        synchronized (batchLock) { pendingInput.clear(); }
        ParcelFileDescriptor previous = rawSocket;
        rawSocket = null;
        if (previous != null) {
            // Its reader closes the descriptor after shutdown wakes the blocked read.
            try {
                Os.shutdown(previous.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (Exception ignored) {}
        }
        return epoch;
    }

    synchronized boolean current(int candidate) { return !closed && candidate == epoch; }

    synchronized boolean trackRawSocket(int candidate, ParcelFileDescriptor socket) {
        if (!current(candidate)) return false;
        rawSocket = socket;
        return true;
    }

    synchronized void forgetRawSocket(ParcelFileDescriptor socket) {
        if (rawSocket != socket) return;
        input = null;
        rawSocket = null;
    }

    synchronized boolean publishInput(int candidate, OutputStream stream) {
        if (!current(candidate)) return false;
        input = stream;
        return true;
    }

    OutputStream input() { return input; }
    boolean hasInput() { return input != null; }

    // Control travels through the same serialized writer as UIN1. A delayed
    // renewal must not suppress fallback after the surface has gone away.
    void renewCaptureLease(int generation, long presentedNs) {
        OutputStream stream = input;
        if (stream == null || generation == 0) return;
        try {
            writer.execute(() -> {
                long age = System.nanoTime() - presentedNs;
                if (age < 0 || age > 600_000_000L) return;
                try {
                    writeIfCurrent(stream, packet(127, 1, 0x31424841, generation), false);
                } catch (IOException ignored) {
                    // Loss of this hint leaves ordinary capture enabled.
                }
            });
        } catch (RejectedExecutionException closedWhileDispatching) {
            // Session already closed.
        }
    }

    void send(int kind, int state, int first, int second) {
        OutputStream stream = input;
        if (stream == null) return;
        long touchNs = System.nanoTime();
        int seq = (inputSeq.incrementAndGet() & 0xffff);
        if (seq == 0) seq = (inputSeq.incrementAndGet() & 0xffff);
        boolean trace = (kind == 2 || kind == 3) ||
                (kind == 1 && (touchNs - lastMoveTraceNs) >= 250_000_000L);
        if (trace && kind == 1) lastMoveTraceNs = touchNs;
        byte[] packet = packet(kind, state, first, second);
        boolean schedule = false;
        synchronized (batchLock) {
            if (kind == 6) {
                // Coalesce consecutive relative mouse deltas by summing dx/dy so no motion is ever lost.
                byte[] tail = pendingInput.peekLast();
                if (tail != null && tail[4] == 6) {
                    ByteBuffer tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
                    tb.putInt(8, tb.getInt(8) + first);
                    tb.putInt(12, tb.getInt(12) + second);
                    packet = null;
                }
            } else if (kind == 1 && pendingInput.size() >= 16) {
                byte[] tail = pendingInput.peekLast();
                if (tail != null && tail[4] == 1) pendingInput.pollLast();
            }
            if (packet != null) pendingInput.addLast(packet);
            if (!batchScheduled) {
                batchScheduled = true;
                schedule = true;
            }
        }
        if (!schedule) return;
        final int logSeq = seq;
        try {
            writer.execute(() -> flushPending(stream, trace, logSeq, kind, state, touchNs));
        } catch (RejectedExecutionException closedWhileDispatching) {
            synchronized (batchLock) { batchScheduled = false; }
        }
    }

    private void flushPending(OutputStream stream, boolean trace, int logSeq, int kind, int state, long touchNs) {
        for (;;) {
            int count = 0;
            synchronized (batchLock) {
                while (count < 64) {
                    byte[] pkt = pendingInput.pollFirst();
                    if (pkt == null) break;
                    System.arraycopy(pkt, 0, batchWire, count * 16, 16);
                    count++;
                }
                if (count == 0) {
                    batchScheduled = false;
                    return;
                }
            }
            try {
                synchronized (stream) {
                    if (input != stream) {
                        synchronized (batchLock) { pendingInput.clear(); batchScheduled = false; }
                        return;
                    }
                    stream.write(batchWire, 0, count * 16);
                    stream.flush();
                }
                if (trace) {
                    trace = false;
                    try {
                        Log.i("UavfInputTrace", "id=" + logSeq + " kind=" + kind + " state=" + state
                                + " batch=" + count + " t_touch_ns=" + touchNs + " t_write_ns=" + System.nanoTime());
                    } catch (RuntimeException ignored) {}
                }
            } catch (IOException error) {
                Log.w("U-AVF", "Guest input write failed", error);
                synchronized (batchLock) { pendingInput.clear(); batchScheduled = false; }
                return;
            }
        }
    }

    void sendAndWait(OutputStream stream, int kind, int state, int first, int second, boolean required)
            throws Exception {
        byte[] packet = packet(kind, state, first, second);
        writer.submit(() -> {
            writeIfCurrent(stream, packet, required);
            return null;
        }).get(5, TimeUnit.SECONDS);
    }

    record RotationLink(int epoch, int generation, OutputStream stream) {}

    synchronized RotationLink rotationLink(int generation) {
        return closed || generation <= 0 || input == null
                ? null : new RotationLink(epoch, generation, input);
    }

    private synchronized boolean current(RotationLink link) {
        return !closed && link.epoch() == epoch && input == link.stream();
    }

    boolean queueWindowsRotation(RotationLink link, int delta, BooleanSupplier wanted,
                                 Consumer<Boolean> complete) {
        if (link == null || delta < 1 || delta > 3 || !current(link)) return false;
        byte[] wire = packet(6, delta, 0x31544f52, link.generation());
        try {
            writer.execute(() -> {
                boolean written = false;
                try {
                    synchronized (link.stream()) {
                        if (current(link) && wanted.getAsBoolean()) {
                            link.stream().write(wire);
                            link.stream().flush();
                            written = true;
                        }
                    }
                } catch (IOException error) {
                    Log.w("U-AVF", "Windows rotation write failed", error);
                } finally {
                    complete.accept(written);
                }
            });
            return true;
        } catch (RejectedExecutionException closing) {
            return false;
        }
    }

    void drain() throws Exception {
        writer.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private void writeIfCurrent(OutputStream stream, byte[] packet, boolean required) throws IOException {
        synchronized (stream) {
            if (input != stream) {
                if (required) throw new IOException("Installer input channel is no longer active");
                return;
            }
            stream.write(packet);
            stream.flush();
        }
    }

    static byte[] packet(int kind, int state, int first, int second) {
        return packet(kind, state, 0, first, second);
    }

    static byte[] packet(int kind, int state, int seq, int first, int second) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).put(MAGIC)
                .put((byte) kind).put((byte) state).putShort((short) (seq & 0xffff)).putInt(first).putInt(second).array();
    }

    @Override public synchronized void close() {
        closed = true;
        begin();
        writer.shutdownNow();
    }
}
