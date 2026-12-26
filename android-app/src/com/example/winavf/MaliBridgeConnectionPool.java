// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.util.concurrent.Semaphore;
import android.util.Log;
import java.io.IOException;

/** Owns the app side of the MaliBridge AVF pool: fixed Linux, demand-driven Windows. */
public final class MaliBridgeConnectionPool implements AutoCloseable {
    // Match the number of guest listeners in malibridge-avf-relay.c.
    private static final int LANES = 24;
    // The Windows relay accepts 48 idle sockets in addition to active clients.
    // Each graphics thread binds one connection for its lifetime.
    static final int WINDOWS_CHANNELS = 48;
    // Distinguish unused sockets from sockets already pinned to a graphics TLS client.
    // Keep bounded, modest unused headroom; never steal or replay an active stream.
    private static final int SPARES = 24;
    static final int WINDOWS_LIMIT = 112;
    private final Semaphore reserve = new Semaphore(SPARES, true);
    private int launched, serving;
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
    private ParcelFileDescriptor seed;
    private ParcelFileDescriptor next(int index) throws IOException, ReflectiveOperationException {
        synchronized(this){
            if (closed) return null;
            if (index==0 && seed!=null) {
                ParcelFileDescriptor fd=seed;
                seed=null;
                return fd;
            }
        }
        return connector.connect(COMMAND_PORT);
    }

    public MaliBridgeConnectionPool(Connector connector, Relay relay) {
        this(connector, relay, LANES);
    }

    public MaliBridgeConnectionPool(Connector connector, Relay relay, int lanes) {
        this(connector, relay, lanes, null);
    }

    MaliBridgeConnectionPool(Connector connector, Relay relay, int lanes, ParcelFileDescriptor first) {
        if (lanes <= 0 || lanes > WINDOWS_CHANNELS || ((lanes==WINDOWS_CHANNELS)!=(first!=null))) throw new IllegalArgumentException("Invalid lane count: " + lanes);
        this.connector = connector;
        this.relay = relay;
        this.lanes = lanes == WINDOWS_CHANNELS ? WINDOWS_LIMIT : lanes;
        this.active = new ParcelFileDescriptor[this.lanes];
        this.seed=first;
        this.workers = new Thread[this.lanes];
    }

    public synchronized void start() {
        if (started || closed) throw new IllegalStateException("MaliBridge connection pool already used");
        started = true;
        grow(lanes == WINDOWS_LIMIT ? SPARES : lanes);
    }
    // Protected by this. Existing workers are reused; no thread creation per RPC.
    private void grow(int demand) {
        while (launched < demand && launched < lanes && !closed) {
            final int lane = launched;
            Thread worker = new Thread(() -> bridge(lane), "MaliBridge AVF " + lane);
            workers[lane] = worker;
            worker.start();
            launched++;
        }
    }

    // Non-consuming readiness at the Android endpoint. The Windows client writes
    // HELLO first, so no Binder/native server is needed until that first byte.
    private void awaitDemand(ParcelFileDescriptor fd) throws IOException {
        StructPollfd poll = new StructPollfd();
        poll.fd = fd.getFileDescriptor();
        poll.events = (short)OsConstants.POLLIN;
        StructPollfd[] fds = new StructPollfd[]{poll};
        while (!closed) {
            try {
                poll.revents = 0;
                if (Os.poll(fds, 2000) == 0) continue;
                if ((poll.revents & OsConstants.POLLIN) != 0) return;
                throw new IOException("Idle relay closed before assignment: " + poll.revents);
            } catch (ErrnoException error) {
                if (error.errno != OsConstants.EINTR) throw new IOException(error);
            }
        }
    }

    private static long endpoint(ParcelFileDescriptor socket) {
        try {
            java.net.SocketAddress local=Os.getsockname(socket.getFileDescriptor());
            if (local instanceof android.system.VmSocketAddress vm)
                return Integer.toUnsignedLong(vm.getSvmPort());
        } catch (ErrnoException | RuntimeException unsupported) {
            // Observability must not change the endpoint lifetime.
        }
        return -1;
    }

    private void windows(int lane) {
        long generation = 0;
        boolean warned = false;
        while (!closed) {
            try { reserve.acquire(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            boolean assigned = false;
            try (ParcelFileDescriptor connection = next(lane)) {
                if (connection == null) throw new IOException("Graphics socket unavailable");
                synchronized (this) {
                    if (closed) return;
                    active[lane] = connection;
                }
                try {
                    long gen = ++generation;
                    long port=endpoint(connection);
                    Log.i(TAG,"QA_POOL idle slot="+lane+" generation="+gen+" port="+port);
                    awaitDemand(connection);
                    int live;
                    synchronized (this) {
                        if (closed) return;
                        live = ++serving;
                        assigned = true;
                        reserve.release();
                        grow(live + SPARES);
                    }
                    warned = false;
                    Log.i(TAG,"QA_POOL demand slot="+lane+" generation="+gen+" port="+port+" serving="+live);
                    int result = relay.run(connection.getFd());
                    if (!closed) Log.i(TAG,"QA_POOL done slot="+lane+" generation="+gen+" port="+port+" rc="+result);
                } finally {
                    synchronized (this) { active[lane] = null; }
                }
            } catch (ReflectiveOperationException | IOException failure) {
                if (!closed && !warned) {
                    Log.d(TAG, "Relay connect or idle wait failed on lane " + lane, failure);
                    warned = true;
                }
            } finally {
                if (!assigned) reserve.release();
                else synchronized (this) { serving--; }
            }
            // Delay per-worker retry only, not replacement on request.
            if (!closed) try { Thread.sleep(20); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }
    private void bridge(int lane) {
        if (lanes == WINDOWS_LIMIT) { windows(lane); return; }
        boolean loggedConnectFailure = false;
        while (!closed) {
            try (ParcelFileDescriptor connection = next(lane)) {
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
        if(seed!=null){try{seed.close();}catch(IOException ignored){} seed=null;}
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
