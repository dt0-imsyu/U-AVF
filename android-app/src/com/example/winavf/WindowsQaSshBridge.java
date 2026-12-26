// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** Forwards QA maintenance traffic from the local ADB shell to the installed guest. */
final class WindowsQaSshBridge {
    private static final int ADB_SHELL_UID = 2000;
    private static final String TAG = "UAVF-QA-Vsock";
    private static final EnumMap<Channel, WindowsQaSshBridge> LISTENERS = new EnumMap<>(Channel.class);

    private enum Channel {
        SSH("uavf_windows_qa_ssh", 3, true),
        GPU_TRACE("uavf_windows_qa_gpu_trace", 1, false),
        GPU_DUMPS("uavf_windows_qa_gpu_dumps", 1, false),
        GPU_ETW("uavf_windows_qa_gpu_etw", 1, false),
        QA_INSTALL_SIGNED_DRIVER("uavf_windows_qa_install_signed_driver", 1, true);

        final String socketName;
        final int slots;
        final boolean duplex;
        final byte[] request;

        Channel(String socketName, int slots, boolean duplex) {
            this.socketName = socketName;
            this.slots = slots;
            this.duplex = duplex;
            request = (name() + "\n").getBytes(StandardCharsets.US_ASCII);
        }
    }

    private final LocalServerSocket listener;
    private final Channel channel;
    private final Semaphore slots;
    private final Set<Connection> clients = ConcurrentHashMap.newKeySet();

    private WindowsQaSshBridge(Channel channel) throws IOException {
        this.channel = channel;
        slots = new Semaphore(channel.slots);
        listener = new LocalServerSocket(channel.socketName);
        new Thread(this::acceptClients, "U-AVF-QA-" + channel.name()).start();
    }

    /** Retain the ADB socket names across guest reboots. Only connections belong to a VM. */
    static synchronized Closeable open(WindowsSetupRuntime runtime) {
        for (Channel channel : Channel.values()) {
            if (LISTENERS.containsKey(channel)) continue;
            try {
                LISTENERS.put(channel, new WindowsQaSshBridge(channel));
            } catch (IOException error) {
                Log.w(TAG, "Could not bind QA channel " + channel, error);
            }
        }
        return () -> detach(runtime);
    }

    private static synchronized void detach(WindowsSetupRuntime runtime) {
        for (WindowsQaSshBridge bridge : LISTENERS.values()) {
            for (Connection client : bridge.clients) {
                if (client.owner == runtime) client.close();
            }
        }
    }

    private void acceptClients() {
        try {
            while (true) {
                LocalSocket client = listener.accept();
                Connection connection = admit(client);
                if (connection == null) {
                    closeQuietly(client);
                    continue;
                }
                new Thread(() -> forward(connection), "U-AVF-QA-" + channel.name() + "-client").start();
            }
        } catch (IOException error) {
            Log.w(TAG, "ADB listener failed for " + channel, error);
            closeQuietly(listener);
            synchronized (WindowsQaSshBridge.class) {
                LISTENERS.remove(channel, this);
                for (Connection connection : clients) connection.close();
            }
        }
    }

    private static final class Connection implements Closeable {
        final LocalSocket client;
        final WindowsSetupRuntime owner;
        private ParcelFileDescriptor remote;
        private boolean closed;

        Connection(LocalSocket client, WindowsSetupRuntime owner) {
            this.client = client;
            this.owner = owner;
        }

        synchronized void attach(ParcelFileDescriptor descriptor) throws IOException {
            if (closed || VmRuntimeService.windowsSetup() != owner)
                throw new IOException("The Windows QA owner changed");
            remote = descriptor;
        }

        @Override public synchronized void close() {
            closed = true;
            if (remote != null) shutdown(remote);
            closeQuietly(client);
        }
    }

    private Connection admit(LocalSocket client) {
        try {
            if (client.getPeerCredentials().getUid() != ADB_SHELL_UID) return null;
        } catch (IOException error) {
            return null;
        }
        synchronized (WindowsQaSshBridge.class) {
            WindowsSetupRuntime owner = VmRuntimeService.windowsSetup();
            if (owner == null || !owner.acceptsQaConnections() || !slots.tryAcquire()) return null;
            Connection connection = new Connection(client, owner);
            clients.add(connection);
            return connection;
        }
    }

    private void forward(Connection connection) {
        LocalSocket client = connection.client;
        try (connection; ParcelFileDescriptor remote = connection.owner.connectVsock(4056);
             var input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(remote.getFileDescriptor()));
             var output = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(remote.getFileDescriptor()))) {
            connection.attach(remote);
            output.write(channel.request);
            if (!channel.duplex) {
                OutputStream host = client.getOutputStream();
                if (channel == Channel.GPU_TRACE) {
                    String anchor = "ANDROID_TIME " + SystemClock.elapsedRealtimeNanos() + " "
                            + System.nanoTime() + "\n";
                    host.write(anchor.getBytes(StandardCharsets.US_ASCII));
                }
                copy(input, host);
                return;
            }
            Thread sending = new Thread(() -> {
                try {
                    copy(client.getInputStream(), output);
                    Os.shutdown(remote.getFileDescriptor(), OsConstants.SHUT_WR);
                } catch (Exception error) {
                    shutdown(remote);
                }
            }, "U-AVF-QA-" + channel.name() + "-send");
            sending.start();
            try {
                copy(input, client.getOutputStream());
            } finally {
                shutdown(remote);
                closeQuietly(client);
                sending.join(1_000);
            }
        } catch (Exception error) {
            Log.d(TAG, channel + " connection ended: " + error.getClass().getSimpleName());
        } finally {
            clients.remove(connection);
            slots.release();
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        int size;
        while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
    }

    private static void shutdown(ParcelFileDescriptor descriptor) {
        try { Os.shutdown(descriptor.getFileDescriptor(), OsConstants.SHUT_RDWR); }
        catch (android.system.ErrnoException ignored) { }
    }

    private static void closeQuietly(Closeable socket) {
        try { socket.close(); }
        catch (IOException ignored) { }
    }
}
