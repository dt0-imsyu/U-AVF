// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.util.Log;
import android.view.Display;
import java.util.function.Supplier;

/** Tracks physical Android display rotation and dispatches ROT1 quarter-turns to installed Windows. */
final class WindowsPhysicalRotation implements AutoCloseable {
    private static final String TAG = "UAVF-WinRot";
    private final Activity activity;
    private final Handler ui;
    private final DisplayConnection connection;
    private final Supplier<DisplayConnection.RotationLink> linkSupplier;
    private final DisplayManager displayManager;
    private final DisplayManager.DisplayListener listener;
    private int confirmedRotation;
    private boolean inFlight;
    private boolean closed;

    WindowsPhysicalRotation(Activity activity, Handler ui, DisplayConnection connection,
                            Supplier<DisplayConnection.RotationLink> linkSupplier,
                            boolean guestStartsPortrait) {
        this.activity = activity;
        this.ui = ui;
        this.connection = connection;
        this.linkSupplier = linkSupplier;
        int now = currentRotation();
        boolean hostPortrait = isPortraitViewport();
        this.confirmedRotation = (hostPortrait == guestStartsPortrait) ? now : ((now + 1) & 3);
        this.displayManager = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
        this.listener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == currentDisplayId()) tryDispatch();
            }
        };
        if (displayManager != null) displayManager.registerDisplayListener(listener, ui);
    }

    private int currentDisplayId() {
        Display d = activity.getDisplay();
        return d != null ? d.getDisplayId() : Display.DEFAULT_DISPLAY;
    }

    private int currentRotation() {
        Display d = activity.getDisplay();
        return d != null ? (d.getRotation() & 3) : 0;
    }

    private boolean isPortraitViewport() {
        var metrics = activity.getResources().getDisplayMetrics();
        return metrics != null && metrics.heightPixels > metrics.widthPixels;
    }

    void tryDispatch() {
        if (closed || inFlight || activity.isDestroyed()) return;
        int target = currentRotation();
        int delta = (target - confirmedRotation) & 3;
        if (delta == 0) return;
        DisplayConnection.RotationLink link = linkSupplier.get();
        if (link == null) return;
        inFlight = true;
        Log.i(TAG, "Dispatching ROT1 quarter_delta=" + delta + " gen=" + link.generation());
        boolean accepted = connection.queueWindowsRotation(link, delta,
                () -> !closed && !activity.isDestroyed(),
                written -> ui.post(() -> {
                    inFlight = false;
                    if (written) confirmedRotation = target;
                    if (!closed && !activity.isDestroyed() && currentRotation() != confirmedRotation) {
                        ui.postDelayed(this::tryDispatch, 150);
                    }
                }));
        if (!accepted) inFlight = false;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (displayManager != null) {
            try { displayManager.unregisterDisplayListener(listener); } catch (RuntimeException ignored) {}
        }
    }
}
