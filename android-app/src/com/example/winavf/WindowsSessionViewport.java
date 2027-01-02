// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.input.GuestInput;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.SystemClock;
import android.view.SurfaceView;
import android.view.View;
import com.example.winavf.runtime.RuntimeTransition;
import com.example.winavf.windows.WindowsWorkspaceConfig;
import java.io.File;

/** Connects the Windows Setup lifecycle to the embedded H.264 viewport. */
final class WindowsSessionViewport implements WindowsSetupSession.View {
    interface Host {
        void selectWindows();
        void begin(RuntimeTransition.Mode mode);
        void refreshTransition();
        void showWorkspace();
        boolean frameVisible();
        void frameLost();
        void geometry(int width, int height);
        void present(int width, int height);
    }

    private final Activity activity;
    private final Handler ui;
    private final RuntimeTransition transition;
    private final GuestDisplaySurfaces surfaces;
    private final FrameSurfaceView frame;
    private final DisplayConnection connection;
    private final GuestInput input;
    private final Host host;
    private final WindowsSetupSession session;
    private int displayLossGeneration;
    private boolean directEnabled;
    private boolean directPresented;
    private boolean directFailed;
    private WindowsPhysicalRotation physicalRotation;

    WindowsSessionViewport(Activity activity, Handler ui, RuntimeTransition transition, GuestDisplaySurfaces surfaces,
                           FrameSurfaceView frame, DisplayConnection connection, GuestInput input, Host host) {
        this.activity = activity;
        this.ui = ui;
        this.transition = transition;
        this.surfaces = surfaces;
        this.frame = frame;
        this.connection = connection;
        this.input = input;
        this.host = host;
        this.session = new WindowsSetupSession(ui, this);
    }

    void attach(WindowsSetupRuntime setup) { session.attach(setup); }
    boolean viewing(WindowsSetupRuntime setup) { return session.viewing(setup); }
    void close() { session.close(); }

    @Override public void attached(WindowsSetupRuntime setup) {
        // A signaled AHB fence does not prove that the producer submitted the final DWM desktop.
        // Keep the complete H.264 output usable while testing the experimental producer.
        WindowsWorkspaceConfig.Config wsCfg = WindowsWorkspaceConfig.load(activity.getFilesDir());
        directEnabled = wsCfg.gpuAccelEnabled()
                && (activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && new File(activity.getFilesDir(), "enable-windows-ahb-qa").isFile();
        directPresented = false;
        directFailed = false;
        host.selectWindows();
        if (setup.installing() && activity instanceof MainActivity ma) {
            ma.applySessionRefreshRate(120);
        }
        if (setup.rebootSuccessor()) showReboot();
        else host.begin(RuntimeTransition.Mode.BOOT);
    }

    @Override public void observed(WindowsSetupRuntime setup) {
        if (transition.visible()) describe(setup, false);
    }

    @Override public void phaseChanged(WindowsSetupRuntime setup, WindowsSetupRuntime.Phase phase) {
        switch (phase) {
            case BOOTING -> event("Virtual machine created", "Windows Setup AVF owner");
            case WAITING_DISPLAY, DISPLAYING -> {
                event("Windows kernel", "KD readback and continue");
                if (surfaces.decoder() == null) retryDisplay(setup);
            }
            case DISPLAY_UNAVAILABLE -> {
                if (setup.manualDisplayRetry()) {
                    host.begin(RuntimeTransition.Mode.DISPLAY_RECONNECT);
                    transition.failure("Windows display connection timed out (vsock 4055).",
                            SystemClock.elapsedRealtime());
                    host.refreshTransition();
                }
            }
            case STOPPING -> {
                if (!setup.restarting()) return;
                detachDisplay();
                host.begin(RuntimeTransition.Mode.REBOOT);
                showReboot();
            }
            default -> {}
        }
    }

    private void showReboot() {
        if (transition.mode() != RuntimeTransition.Mode.REBOOT) host.begin(RuntimeTransition.Mode.REBOOT);
        event("VM stopped", "AVF reboot callback");
    }

    private void describe(WindowsSetupRuntime setup, boolean active) {
        transition.setWindowsPostInstall(setup.postInstallStart());
        if (setup.installing()) event("Windows installation", active ? "Guided install active" : "Guided install requested");
        else if (setup.setupEnvironment()) event("Windows setup", active ? "WinPE active" : "WinPE requested");
    }

    @Override public void finished(WindowsSetupRuntime setup, WindowsSetupRuntime.Phase phase) {
        if (phase == WindowsSetupRuntime.Phase.FAILED) {
            transition.failure(setup.error(), SystemClock.elapsedRealtime());
            host.refreshTransition();
        } else {
            if (transition.operation() == RuntimeTransition.Mode.SHUTDOWN) {
                event("VM stopped", "Windows AVF owner finished");
                host.refreshTransition();
            }
            transition.dismiss();
            host.showWorkspace();
        }
    }

    @Override public void detachDisplay() {
        displayLossGeneration++;
        directPresented = false;
        if (physicalRotation != null) { physicalRotation.close(); physicalRotation = null; }
        input.releaseKeys();
        connection.begin();
        if (activity instanceof MainActivity ma) ma.applySessionRefreshRate(0);
        surfaces.closeMavk();
        surfaces.closeEncoded();
        frame.setEncodedMode(false, 0, 0);
        host.frameLost();
    }

    private void ensureWindowsMaliBridge(WindowsSetupRuntime setup) {
        if (!setup.installedBoot() || directFailed
                || surfaces.renderer() != null || activity.isDestroyed()) return;
        if (!WindowsWorkspaceConfig.load(activity.getFilesDir()).gpuAccelEnabled()) {
            setup.reportMavkBridgeState("disabled", "");
            return;
        }
        if (setup.vm() == null) return;
        setup.reportMavkBridgeState("starting", "");
        SurfaceView mavkView = surfaces.openMavk();
        mavkView.setZOrderMediaOverlay(true);
        // A display choice must not disconnect the Vulkan ICD already used by Windows.
        // The runtime keeps this surface attached even while its layer is hidden.
        if (!directEnabled) mavkView.setVisibility(View.INVISIBLE);
        int hz = activity instanceof MainActivity ma ? ma.requestedWindowsRefreshHz() : 120;
        if (activity instanceof MainActivity ma) ma.applySessionRefreshRate(hz);
        var renderer = new MavkDisplayRuntime(activity, setup, hz, null, () -> {
            setup.reportMavkBridgeState("connected", "");
            if (!directEnabled || !surfaces.ownsMavk(mavkView)
                    || !session.viewing(setup) || activity.isDestroyed()) return;
            if (setup.phase() == WindowsSetupRuntime.Phase.DISPLAY_UNAVAILABLE) setup.retryDisplay();
            if (!setup.displayReady()) return;
            directPresented = true;
            displayLossGeneration++;
            surfaces.fitMavk();
            // Keep encodedSurface VISIBLE underneath mavkView (which uses ZOrderMediaOverlay=true):
            // setting encodedSurface to GONE destroys its SurfaceHolder and tears down vsock:4055 input.
            OpenAvfHost compose = OpenAvfHost.active();
            if (compose != null) compose.bringToFront();
            host.geometry(surfaces.renderer().frameWidth(), surfaces.renderer().frameHeight());
            host.present(surfaces.renderer().frameWidth(), surfaces.renderer().frameHeight());
            if (physicalRotation == null) {
                physicalRotation = new WindowsPhysicalRotation(activity, ui, connection, () -> {
                    EncodedDisplayProbe dec = surfaces.decoder();
                    return dec == null ? null : connection.rotationLink(dec.windowsPhysicalGridGeneration());
                });
            }
            physicalRotation.tryDispatch();
            android.util.Log.i("UAVF-WinMali", "Switched Windows viewport to direct 3-AHB MaliBridge SurfaceControl");
        }, reason -> {
            android.util.Log.w("UAVF-WinMali", "Windows MaliBridge inactive/fallback: " + reason);
            setup.reportMavkBridgeState("failed", reason == null ? "MaliBridge disconnected" : reason);
            if (!surfaces.ownsMavk(mavkView) || !session.viewing(setup) || activity.isDestroyed()) return;
            directPresented = false;
            directFailed = true;
            if (physicalRotation != null) { physicalRotation.close(); physicalRotation = null; }
            surfaces.setEncodedVisible(true);
            if (activity instanceof MainActivity ma) ma.applySessionRefreshRate(0);
        surfaces.closeMavk();
            EncodedDisplayProbe decoder = surfaces.decoder();
            if (decoder != null && decoder.hasActiveDesktopFrame()) {
                host.geometry(decoder.streamWidth(), decoder.streamHeight());
                host.present(decoder.streamWidth(), decoder.streamHeight());
            } else {
                host.frameLost();
                if (setup.phase() == WindowsSetupRuntime.Phase.DISPLAY_UNAVAILABLE) setup.retryDisplay();
                if (!transition.visible()) host.begin(RuntimeTransition.Mode.DISPLAY_RECONNECT);
                retryDisplay(setup);
            }
        }, () -> directEnabled && surfaces.ownsMavk(mavkView) && host.frameVisible());
        if (directEnabled) renderer.onConfirmedPresent(presentedNs -> {
            if (!directPresented || directFailed || !surfaces.ownsMavk(mavkView)
                    || !session.viewing(setup) || !host.frameVisible() || !mavkView.isShown()
                    || !activity.hasWindowFocus() || presentedNs <= 0) return;
            EncodedDisplayProbe decoder = surfaces.decoder();
            if (decoder != null && decoder.captureGeneration() != 0) {
                int dw = decoder.streamWidth(), dh = decoder.streamHeight();
                int rw = renderer.frameWidth(), rh = renderer.frameHeight();
                boolean sameOrRotated = (dw == rw && dh == rh) || (dw == rh && dh == rw);
                if (sameOrRotated && rw > 0 && rh > 0) {
                    connection.renewCaptureLease(decoder.captureGeneration(), presentedNs);
                }
            }
        });
        renderer.onPresentedGeometryChanged(() -> {
            if (!directPresented || !surfaces.ownsMavk(mavkView) || !session.viewing(setup)) return;
            surfaces.fitMavk();
            int width = renderer.frameWidth(), height = renderer.frameHeight();
            host.geometry(width, height);
            // Absolute touch and mouse use the frame view, not GuestFrameSession.
            // Keep both in sync after the first AHB changes mode (e.g. 1024x768 -> 1920x1200).
            frame.setEncodedMode(true, width, height);
            android.util.Log.i("UAVF-WinMali", "Direct AHB input extent=" + width + "x" + height);
        });
        surfaces.useRenderer(renderer);
        renderer.start(mavkView);
    }

    @Override public void retryDisplay(WindowsSetupRuntime setup) {
        if (!session.viewing(setup) || (setup.phase() != WindowsSetupRuntime.Phase.WAITING_DISPLAY
                && setup.phase() != WindowsSetupRuntime.Phase.DISPLAYING)) return;
        int epoch = connection.begin();
        SurfaceView surface = surfaces.openEncoded();
        surface.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> surfaces.fitEncoded());
        float reqHz = activity instanceof MainActivity ma ? (float) ma.requestedWindowsRefreshHz() : 120f;
        var decoder = new EncodedDisplayProbe(activity, setup, reqHz, () -> displayEnded(setup, surface, epoch), 640, 480);
        decoder.acceptNativeWindowsMode(setup.installedBoot() || setup.hasDisplayedFrame());
        decoder.onStreamGeometry(() -> updateGeometry(surface, decoder));
        decoder.onWindowsRotationCapability(generation -> {
            if (activity.isDestroyed() || !session.viewing(setup) || !directPresented
                    || physicalRotation == null || generation <= 0) return;
            physicalRotation.tryDispatch();
        });
        surfaces.useDecoder(decoder);
        ensureWindowsMaliBridge(setup);
        decoder.startEmbedded(surface, stream -> {
            if (surfaces.ownsEncoded(surface)) connection.publishInput(epoch, stream);
        }, () -> firstFrame(setup, surface, decoder), () -> {
            if (owns(surface)) retryDisplay(setup);
        });
    }

    private boolean owns(SurfaceView surface) { return surfaces.ownsEncoded(surface) && !activity.isDestroyed(); }

    private void updateGeometry(SurfaceView surface, EncodedDisplayProbe decoder) {
        if (!owns(surface)) return;
        if (!directPresented) host.geometry(decoder.streamWidth(), decoder.streamHeight());
        surfaces.fitEncoded();
    }

    private void firstFrame(WindowsSetupRuntime setup, SurfaceView surface, EncodedDisplayProbe decoder) {
        if (!owns(surface) || !setup.displayReady()) return;
        displayLossGeneration++;
        updateGeometry(surface, decoder);
        if (setup.setupEnvironment()) event("Windows setup frame", "Validated WinPE Surface frame");
        // During hybrid unattended installation, keep the 120 Hz dot-matrix InstallerView visible
        // instead of exposing raw WinPE console windows.
        if (setup.installing()) {
            OpenAvfHost compose = OpenAvfHost.active();
            if (compose != null) compose.onJavaStateChanged();
            return;
        }
        if (!directPresented) host.present(decoder.streamWidth(), decoder.streamHeight());
        ensureWindowsMaliBridge(setup);
    }

    private void displayEnded(WindowsSetupRuntime setup, SurfaceView surface, int epoch) {
        if (!owns(surface) || !setup.active() || !connection.publishInput(epoch, null)) return;
        EncodedDisplayProbe decoder = surfaces.decoder();
        boolean exhausted = decoder != null && decoder.windowsConnectExhausted();
        if (directPresented) {
            // Keep the validated AHB output while replacing the separate video/input stream.
            if (!exhausted) ui.postDelayed(() -> {
                if (owns(surface) && session.viewing(setup) && setup.active()) retryDisplay(setup);
            }, 250);
            return;
        }
        host.frameLost();
        setup.displayFailed(exhausted);
        if (exhausted) return;
        int loss = ++displayLossGeneration;
        // Sign-in can replace the capture stream briefly. Keep the guest alive while it reconnects.
        ui.postDelayed(() -> {
            if (loss != displayLossGeneration || !session.viewing(setup) || !setup.active()
                    || host.frameVisible() || transition.mode() == RuntimeTransition.Mode.REBOOT
                    || transition.mode() == RuntimeTransition.Mode.SHUTDOWN) return;
            if (!transition.visible()) host.begin(RuntimeTransition.Mode.DISPLAY_RECONNECT);
            describe(setup, true);
            event("Windows display reconnecting", "Waiting for replacement stream");
        }, 2500);
    }

    private void event(String name, String detail) {
        transition.event(name, detail, SystemClock.elapsedRealtime());
    }
}
