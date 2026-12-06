// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.IOException;

/** Owns the app side of the fixed-size MaliBridge AVF connection pool. */
public final class MaliBridgeConnectionPool implements AutoCloseable {
    // Match the number of guest listeners in malibridge-avf-relay.c.
    private static final int LANES = 24;
    private static final int COMMAND_PORT = 4057;
    private static final String TAG = "UavfMaliBridge";

    @FunctionalInterface
    public interface Connector {
        ParcelFileDescriptor connect(int port) throws ReflectiveOperationException, IOException;
    }

    @FunctionalInterface
    public interface Relay {
        int run(int descriptor);
    }

    private final Connector connector;
    private final Relay relay;
    private final int lanes;
    private final ParcelFileDescriptor[] active;
    private final Thread[] workers;
    private volatile boolean closed;
    private boolean started;

    public MaliBridgeConnectionPool(Connector connector, Relay relay) {
        this(connector, relay, LANES);
    }

    public MaliBridgeConnectionPool(Connector connector, Relay relay, int lanes) {
        if (lanes <= 0 || lanes > LANES) throw new IllegalArgumentException("Invalid lane count: " + lanes);
        this.connector = connector;
        this.relay = relay;
        this.lanes = lanes;
        this.active = new ParcelFileDescriptor[lanes];
        this.workers = new Thread[lanes];
    }

    public synchronized void start() {
        if (started || closed) throw new IllegalStateException("MaliBridge connection pool already used");
        started = true;
        for (int index = 0; index < lanes; index++) {
            final int lane = index;
            workers[lane] = new Thread(() -> bridge(lane), "MaliBridge AVF " + lane);
            workers[lane].start();
        }
    }

    private void bridge(int lane) {
        boolean loggedConnectFailure = false;
        while (!closed) {
            try (ParcelFileDescriptor connection = connector.connect(COMMAND_PORT)) {
                if (connection == null) throw new IOException("AVF returned no graphics socket");
                synchronized (this) {
                    if (closed) return;
                    active[lane] = connection;
                }
                loggedConnectFailure = false;
                try {
                    int result = relay.run(connection.getFd());
                    if (result != 0 && !closed)
                        Log.w(TAG, "Relay lane " + lane + " returned " + result);
                } finally {
                    synchronized (this) {
                        active[lane] = null;
                    }
                }
            } catch (ReflectiveOperationException | IOException failure) {
                if (!closed && !loggedConnectFailure) {
                    Log.d(TAG, "Waiting for graphics socket on lane " + lane, failure);
                    loggedConnectFailure = true;
                }
            }
            // Keep a broken socket or an unavailable guest from spinning the host.
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        for (int lane = 0; lane < lanes; lane++) {
            ParcelFileDescriptor connection = active[lane];
            if (connection != null) {
                try {
                    // Closing a descriptor alone does not wake a native blocking read.
                    Os.shutdown(connection.getFileDescriptor(), OsConstants.SHUT_RDWR);
                } catch (ErrnoException ignored) {
                    // The relay also closes naturally when the peer exits.
                }
            }
            if (workers[lane] != null) workers[lane].interrupt();
        }
    }
}
