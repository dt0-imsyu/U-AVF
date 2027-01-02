// Mixed provenance: inherited material retains Apache-2.0.
// Original new U-AVF contributions: see LICENSE_SCOPE.md and LICENSE-UAVF.txt.
// No third-party or previously granted rights are withdrawn.
package com.example.winavf;

import com.example.winavf.input.GuestInput;
import com.example.winavf.input.SessionEdgeGesture;

import com.example.winavf.ui.AvfPermissionScreen;
import com.example.winavf.ui.CompatibilityScreen;
import com.example.winavf.ui.InstallRecoveryScreen;
import com.example.winavf.ui.InstallStatusScreen;
import com.example.winavf.ui.ProductDialog;
import com.example.winavf.ui.ProductTabs;
import com.example.winavf.ui.ScreenLayout;
import com.example.winavf.ui.UiLanguage;
import com.example.winavf.ui.WelcomeScreen;
import com.example.winavf.ui.WorkspaceSettingsScreen;

import static com.example.winavf.IoUtil.rootMessage;

import com.example.winavf.runtime.RuntimeTransition;
import com.example.winavf.GuestVmSession.PowerAction;

import com.example.winavf.runtime.VmLifecycle;

import com.example.winavf.UbuntuWorkspaceMedia.Installer;
import com.example.winavf.UbuntuWorkspaceMedia.Request;
import com.example.winavf.navigation.ProductNavigation;
import com.example.winavf.navigation.ProductNavigation.Location;
import com.example.winavf.navigation.ProductScreen;
import com.example.winavf.UbuntuLiveSessionMedia.Profile;
import com.example.winavf.workspace.DisplaySettings;
import com.example.winavf.workspace.DisplaySettings.Mode;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Build.VERSION;
import android.text.TextUtils.TruncateAt;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.view.View;
import android.view.WindowInsetsController;
import android.view.WindowInsets.Type;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends androidx.activity.ComponentActivity {
   private volatile String plasmaInstallState = "unavailable";
   private static final String UBUNTU_PERSISTENT_REPORT_NAME = "ubuntu-install-runtime-report.txt";
   private TextView status;
   private FrameSurfaceView frameSurface;
   private GuestDisplaySurfaces displaySurfaces;
   private SessionControls sessionControls;
   private UbuntuDisplaySession ubuntuDisplay;
   private UbuntuLaunchFlow ubuntuLaunch;
   private GuestVmSession guestSession;
   private UbuntuGuestServices ubuntuServices;
   private WindowsImagePatches imagePatches;
   private UbuntuSettingsTabs ubuntuSettingsTabs;
   private final VmLifecycle lifecycle = new VmLifecycle();
   private final RuntimeTransition transition = new RuntimeTransition();
   private RuntimeDiagnostics diagnostics;
   private UbuntuWorkspaceStorage ubuntuStorage;
   private UbuntuWorkspaceActions ubuntuActions;
   private WorkspaceScreens workspaceScreens;
   private GuestMediaFiles guestMediaFiles;
   private TransitionController transitionController;
   private volatile boolean activityDestroyed;
   private DiagnosticVmLaunches diagnosticLaunches;
   private DiagnosticCommands diagnosticCommands;
   private FrameLayout page;
   private FrameLayout homePanel;
   private final ProductTabs productTabs = new ProductTabs();
   private WorkspaceSettingsScreen workspaceSettingsView;
   private boolean awaitingKeyboardCapture;
   private TextView productStatus;
   private ConsoleFrameDecoder frameDecoder;
   private final GuestFrameSession frameSession = new GuestFrameSession();
   private final DiagnosticSerialCapture diagnosticSerial = new DiagnosticSerialCapture();
   private volatile int observedFrameCount;
   private final AtomicBoolean frameRevealPostQueued = new AtomicBoolean();
   private ProductKdBridge kdBridge;
   private volatile LaunchProfile selectedProfile;
   private GuestIsoPicker isoPicker;
   private WindowsSetupFlow windowsSetup;
   private ProductScreen productScreen;
   private final ProductNavigation navigation = new ProductNavigation();
   private boolean returningBack;
   private CompatibilitySession compatibility;
   private DiagnosticsScreens diagnosticScreens;
   private CompatibilityScreen compatibilityView;
   private boolean compatibilityViewRunning;
   private String createWorkspaceOs;
   private String draftUbuntuTitle="";
   private String workspaceSettingsTab;
   private int workspaceSettingsPreviousTab=-1;
   private boolean wizardSettingsActive;
   private final SessionEdgeGesture edgeGesture = new SessionEdgeGesture();
   private String currentNotice;
   private Handler uiHandler;
   private OpenAvfHost composeHost;
   private FrameLayout uiSink;

   public MainActivity() {
      this.selectedProfile = MainActivity.LaunchProfile.WINDOWS;
      this.productScreen = ProductScreen.ONBOARDING;
      this.createWorkspaceOs = "ubuntu";
      this.workspaceSettingsTab = "Performance";
      this.frameSession.observeGeometry(1280, 800);
      this.currentNotice = "";
   }

   @Override public void onCreate(Bundle savedState) {
      super.onCreate(savedState);
      this.initializeControllers();
      this.initializeWindow();
      this.initializeViewport();
      this.addProductControls();
      this.initializeFrameDecoder();
      this.setContentView(this.page);
      this.composeHost = new OpenAvfHost(this);
      this.composeHost.attach(this.page);
      this.page.setFocusableInTouchMode(true);
      this.page.requestFocus();
      if (!this.windowsSetup.handleFirmwareControl(this.getIntent(), this.lifecycle))
         this.diagnosticCommands.handle(this.getIntent());
      this.handleRemoteTestIsoIntent(this.getIntent());
      this.restoreProductNavigation(savedState);
      guestSession.reconnectRunningFrameVmIfPresent();
      if (savedState == null) {
         ThermalProbe.runAsync(this);
         var app = this.getApplicationContext();
         var prefs = this.getPreferences(0);
         boolean lastWin = this.selectedProfile == LaunchProfile.WINDOWS;
         var lastWinCfg = com.example.winavf.windows.WindowsWorkspaceConfig.load(app.getFilesDir());
         int lastRamMb = lastWin ? Math.max(4, lastWinCfg.ramGib()) * 1024
               : Math.max(2, Math.min(6, prefs.getInt("linux_ram_gib", 4))) * 1024;
         int lastCpu = lastWin ? (lastWinCfg.oneCpu() ? 1 : Runtime.getRuntime().availableProcessors())
               : (prefs.getBoolean("linux_one_cpu", false) ? 1 : Runtime.getRuntime().availableProcessors());
         String lastGfx = lastWin ? (lastWinCfg.gpuAccelEnabled() ? "mavk" : "software")
               : prefs.getString(GraphicsProfile.PREFERENCE, "llvmpipe");
         ProcessExitMonitor.checkPreviousExitAsync(app, this.compatibility.sharing(),
               lastWin ? "windows" : "ubuntu", lastGfx, lastCpu, lastRamMb, this.diagnostics);
         new Thread(() -> {
            try {
               WindowsSetupDisk.removeInterruptedPreparation(app);
            } catch (IOException error) {
               Log.w("UAVF-Windows-Setup", "Could not remove interrupted ISO preparation", error);
            }
            if (VmRuntimeService.runningVm() == null && !isManagedVmRunning()) {
               cleanupTemporaryLiveCache(app);
            }
         }, "U-AVF-ISO-cleanup").start();
      }
   }

   private void initializeControllers() {
      this.uiHandler = new Handler(this.getMainLooper());
      this.transitionController = this.createTransitionController();
      this.ubuntuServices = this.createUbuntuGuestServices();
      this.guestSession = this.createGuestVmSession();
      this.imagePatches = new WindowsImagePatches(this, this::show);
      this.diagnostics = new RuntimeDiagnostics(this.getPreferences(0));
      this.guestMediaFiles = new GuestMediaFiles(this);
      this.ubuntuStorage = new UbuntuWorkspaceStorage(this, this.getPreferences(0), this.lifecycle,
            () -> this.isManagedVmRunning() || this.guestSession.hasFrameGuest());
      this.ubuntuActions = new UbuntuWorkspaceActions(this, this.ubuntuStorage, this.guestMediaFiles,
            () -> this.isManagedVmRunning() || this.guestSession.hasFrameGuest(), () -> this.draftUbuntuTitle,
            this::openUbuntuIsoPicker, this::startPersistentUbuntu, this::renderProductScreen, this::show);
      this.windowsSetup = new WindowsSetupFlow(this,
            () -> !this.activityDestroyed && this.productScreen == ProductScreen.WINDOWS_HOME,
            this::isManagedVmRunning,
            () -> this.showWorkspaceScreen(ProductScreen.WINDOWS_HOME),
            this::openWindowsIsoPicker,
            this::startPreparedWindowsSetup);
      this.isoPicker = new GuestIsoPicker(this, this.windowsSetup::selectIso,
            this::onUbuntuIsoImported, this::show);
      this.workspaceScreens = this.createWorkspaceScreens();
      this.ubuntuSettingsTabs = this.createUbuntuSettingsTabs();
      this.compatibility = new CompatibilitySession(this, this.uiHandler, this.lifecycle, this.diagnostics,
            this::isManagedVmRunning, this::hasAvfPermissions, this::releaseVersionLabel, this::onCompatibilityChanged,
            this::onCompatibilityPermissionFailure);
      this.diagnosticScreens = this.createDiagnosticsScreens();
      this.ubuntuLaunch = this.createUbuntuLaunchFlow();
      this.initializeDebugCommands();
   }

   /** Wires the boot/shutdown overlay to the screen and the session controls. */
   private TransitionController createTransitionController() {
      return new TransitionController(this, this.transition, this.uiHandler,
            new TransitionController.Host() {
               @Override public boolean canForceStop() { return isManagedVmRunning(); }
               @Override public void stopUbuntuBoot() {
                  beginRuntimeTransition(RuntimeTransition.Mode.SHUTDOWN);
                  guestSession.stopBoot();
               }
               @Override public void requestUbuntuShutdown() {
                  sessionControls.closeImmediately();
                  new Thread(MainActivity.this::stopSelectedProfile, "U-AVF-stop-confirmed").start();
               }
               @Override public void stopWindowsLaunch() {
                  WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
                  if (setup != null && VmRuntimeService.windowsSetupBusy())
                     requestWindowsStop(setup);
               }
               @Override public void dismissed() { renderProductScreen(ProductScreen.MODE_SELECTION); }
               @Override public void reportFailure(boolean windows, RuntimeTransition.Mode operation, String detail) {
                  sendRuntimeFailure(windows, operation, detail);
               }
               @Override public void recordEvents() { recordObservedRuntimeEvents(); }
               @Override public void desktopRevealed() { showRunningDesktop(); }
               @Override public boolean isWindows() { return selectedProfile == LaunchProfile.WINDOWS; }
            });
   }
   private void sendRuntimeFailure(boolean windows, RuntimeTransition.Mode operation, String detail) {
      if (RuntimeTransition.isStorageFailure(detail)) return;
      Context app = getApplicationContext();
      String reportId = CompatibilityReportSchema.testId(java.time.Instant.now());
      var prefs = this.getPreferences(0);
      var winCfg = com.example.winavf.windows.WindowsWorkspaceConfig.load(app.getFilesDir());
      String graphicsProfile = windows
            ? (winCfg.gpuAccelEnabled() ? "mavk" : "software")
            : (prefs.getBoolean("linux_current_boot_mavk", false) ? "mavk"
               : prefs.getString(GraphicsProfile.PREFERENCE, "llvmpipe"));
      int vcpuCount = windows
            ? (winCfg.oneCpu() ? 1 : Runtime.getRuntime().availableProcessors())
            : (prefs.getBoolean("linux_one_cpu", false) ? 1 : Runtime.getRuntime().availableProcessors());
      int vmRamMb = windows
            ? Math.max(4, winCfg.ramGib()) * 1024
            : Math.max(2, Math.min(6, prefs.getInt("linux_ram_gib", 4))) * 1024;
      java.util.Set<String> observedEvents = new java.util.LinkedHashSet<>(this.transition.events().keySet());
      new Thread(() -> {
         String result;
         try {
            String consoleTail = readLatestGuestConsoleTail(app, windows);
            CompatibilityUpload.sendRuntimeIncident(app, reportId, windows ? "WINDOWS" : "UBUNTU",
                  operation.name(), detail, graphicsProfile, vcpuCount, vmRamMb, observedEvents, consoleTail);
            result = "Отчёт об ошибке отправлен";
         } catch (Exception failure) {
            android.util.Log.w("UAVF-Report", "Runtime incident submission failed", failure);
            result = "Не удалось отправить отчёт об ошибке";
         }
         String message = result;
         uiHandler.post(() -> MainActivity.this.show(message));
      }, "U-AVF-runtime-report").start();
   }

   private static String readLatestGuestConsoleTail(Context app, boolean windows) {
      return readLatestGuestConsoleTailFromDirs(app.getExternalFilesDir(null), app.getFilesDir(), windows);
   }

   static String readLatestGuestConsoleTailFromDirs(File extDir, File intDir, boolean windows) {
      if (windows) {
         StringBuilder out = new StringBuilder();
         File winRuntime = new File(intDir, "windows-setup-runtime");
         File serialBin = new File(winRuntime, "serial.bin");
         if (serialBin.isFile() && serialBin.length() > 0) {
            out.append("UART_EVIDENCE: ").append(WindowsKdUart.bootEvidence(winRuntime)).append('\n');
            String asciiTail = CompatibilityUpload.readSanitizedBinaryTail(serialBin, 16384);
            if (!asciiTail.isEmpty()) out.append(asciiTail);
         }
         if (out.length() == 0) {
            File fallback = newestFile(new File[]{extDir, intDir},
                  new String[]{"windows-setup-uart.log", "windows-installed-uart.log", "serial.log"});
            String tail = CompatibilityUpload.readFileTail(fallback, 16384);
            if (!tail.isEmpty()) out.append(tail);
         }
         return out.toString().trim();
      }
      StringBuilder out = new StringBuilder();
      File serial = newestFile(new File[]{extDir, intDir}, new String[]{
            "ubuntu-persistent-serial.log",
            "frame-bridge-test-serial.log",
            "ubuntu-gnome-serial.log",
            "ubuntu-gnome-q1-serial.log",
            "generic-ubuntu-serial.log",
            "ubuntu-persistent-console.log",
            "ubuntu-live-console.log",
            "serial.log",
      });
      String serialTail = CompatibilityUpload.readFileTail(serial, 20480);
      if (!serialTail.isEmpty()) {
         out.append("# ").append(serial.getName()).append('\n').append(serialTail).append('\n');
      }
      File launchDiag = newestFile(new File[]{extDir, intDir}, new String[]{"ubuntu-vm-launch-diagnostics.txt"});
      String diagTail = CompatibilityUpload.readFileTail(launchDiag, 4096);
      if (!diagTail.isEmpty()) {
         out.append("# ubuntu-vm-launch-diagnostics.txt\n").append(diagTail);
      }
      return out.toString().trim();
   }

   private static File newestFile(File[] dirs, String[] names) {
      File newest = null;
      for (File dir : dirs) {
         if (dir == null) continue;
         for (String name : names) {
            File f = new File(dir, name);
            if (f.isFile() && f.length() > 0 && (newest == null || f.lastModified() > newest.lastModified())) {
               newest = f;
            }
         }
      }
      return newest;
   }
   private UbuntuGuestServices createUbuntuGuestServices() {
      return new UbuntuGuestServices(this, lifecycle, transition, new UbuntuGuestServices.Host() {
         public boolean installedDiskExists() { return persistentUbuntuDiskFile().isFile(); }
         public void resetPlasmaState() { plasmaInstallState = "unavailable"; }
         public String plasmaState() { return plasmaInstallState; }
         public void updatePlasmaState(String state) { MainActivity.this.updatePlasmaInstallState(state); }
         public void displayGuestReady(boolean ready) { ubuntuDisplay.guestReady(ready); }
         public void startDisplay(Object vm) { startUbuntuFrameBridge(vm); }
         public void refreshTransition() { MainActivity.this.transitionController.refresh(); }
         public void show(String message) { MainActivity.this.show(message); }

      });
   }

   private GuestVmSession createGuestVmSession() {
      return new GuestVmSession(this, uiHandler, lifecycle, transition, diagnosticSerial, new GuestVmSession.Host() {
         public void attachWindows(WindowsSetupRuntime setup) { windowsSession.attach(setup); }
         public void selectUbuntu() { selectedProfile = LaunchProfile.LINUX; }
         public GuestVmSession.GuestOs selectedOs() {
            return selectedProfile == LaunchProfile.LINUX ? GuestVmSession.GuestOs.UBUNTU : GuestVmSession.GuestOs.WINDOWS;
         }
         public boolean destroyed() { return activityDestroyed; }
         public boolean frameVisible() { return frameSession.visible(); }
         public boolean isManagedVmRunning() { return MainActivity.this.isManagedVmRunning(); }
         public File persistentUbuntuDiskFile() { return MainActivity.this.persistentUbuntuDiskFile(); }
         public ConsoleFrameDecoder frameDecoder() { return frameDecoder; }
         public void startUbuntuFrameBridge(Object vm) { MainActivity.this.startUbuntuFrameBridge(vm); }
         public void startPersistentUbuntu(Request request) { MainActivity.this.startPersistentUbuntu(request); }
         public void startUbuntuLive() { MainActivity.this.startUbuntuLive(); }
         public void finishHandoff() { ubuntuLaunch.finishHandoff(); }
         public void beginRuntimeTransition(RuntimeTransition.Mode mode) { MainActivity.this.beginRuntimeTransition(mode); }
         public void refreshTransition() { MainActivity.this.transitionController.refresh(); }
         public void refreshTransitionView() { MainActivity.this.transitionController.refresh(); }
         public GuestControl control() { return ubuntuServices.control(); }
         public void disconnectGuestControls(String detail) { ubuntuServices.disconnect(detail); }
         public void resetGuestFrameSurface() { MainActivity.this.resetGuestFrameSurface(); }
         public void hideStoppedGuestControls() { MainActivity.this.hideStoppedGuestControls(); }
         public void showStoppedWorkspace(boolean temporary) {
            renderProductScreen(stoppedWorkspaceScreen(temporary));
            if (temporary) {
               Context app = getApplicationContext();
               new Thread(() -> {
                  if (VmRuntimeService.runningVm() == null && !isManagedVmRunning() && lifecycle.beginStorageMutation()) {
                     try {
                        cleanupTemporaryLiveCache(app);
                     } finally {
                        lifecycle.endStorageMutation();
                     }
                  }
               }, "U-AVF-live-cache-cleanup").start();
            }
         }
         public void showInstallHandoff() {
            MainActivity.this.hideStoppedGuestControls();
            status.setVisibility(View.VISIBLE);
            status.setText("Preparing the installed Ubuntu system…");
            show("Install session ended; checking the persistent boot handoff.");
         }
         public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private void initializeDebugCommands() {
      var windowsBootProbes = new WindowsBootProbes(this.getExternalFilesDir(null), this::show);
      this.diagnosticLaunches = new DiagnosticVmLaunches(this, this.guestMediaFiles, windowsBootProbes,
            this.diagnosticSerial, new DiagnosticVmLaunches.Host() {
         public boolean skipValidation() { return skipDiskValidation(); }
         public void resetFrames(boolean hide) {
            if (hide) frameSession.reset();
            observedFrameCount = 0;
         }
         public int observedFrames() { return observedFrameCount; }
         public void applyStagedPatch(File staging, File disk) throws Exception { imagePatches.applyStaged(staging, disk); }
         public void attachAndRun(Object vm, String consoleLog) throws Exception {
            guestSession.attachAndRunDiagnostic(vm, consoleLog);
         }
         public void probeUbuntu(Object vm) { ubuntuLaunch.probe(vm, false); }
         public void attachUbuntuDisplay(Object vm) { startUbuntuFrameBridge(vm); }
         public void show(String message) { MainActivity.this.show(message); }
      });
      this.diagnosticCommands = new DiagnosticCommands(this, this.diagnosticLaunches,
            new UbuntuBlockIoAudit(this, this::show),
            new AvfDebugDiagnostics(this, this.guestMediaFiles, this::show),
            new ConsoleLoopbackProbe(this, this.guestMediaFiles, this::show),
            new WindowsDiagnosticDiskReports(this, this::show), this.displayConnection,
            new DiagnosticCommands.Host() {
         public void showWelcome() { renderProductScreen(ProductScreen.ONBOARDING); }
         public boolean running() { return isManagedVmRunning(); }
         public VmLifecycle.State lifecycleState() { return lifecycle.state(); }
         public void selectUbuntu(boolean save) {
            if (save) selectProfile(LaunchProfile.LINUX);
            else selectedProfile = LaunchProfile.LINUX;
         }
         public void startLive() { startUbuntuLive(); }
         public void startLive(Profile profile) { startUbuntuLive(profile); }
         public void stop() { stopSelectedProfile(); }
         public void rollback() { imagePatches.rollback(); }
         public void startDebugger(String token) { startProductKdBridge(token); }

         public void stopDebugger() { stopProductKdBridge(); }
         public Object ubuntuGuest() { return ubuntuDisplay.guest(); }
         public void attachDisplay(Object vm) { startUbuntuFrameBridge(vm); }
         public void feedFrame(byte[] frame) { frameDecoder.feed(frame, 0, frame.length); }
         public void show(String message) { MainActivity.this.show(message); }

         /**
          * QA hook: renders the failure card for one platform without a VM.
          *
          * The card is normally reached only through a real boot failure, which is
          * impractical to reproduce on demand. This keeps the real rendering path:
          * it sets the same ERROR state and refreshes the same overlay.
          */
         public void previewBootFailure(String os, boolean windows) {
            if (activityDestroyed) return;
            selectedProfile = windows ? LaunchProfile.WINDOWS : LaunchProfile.LINUX;
            transitionController.begin(RuntimeTransition.Mode.BOOT);
            transition.failure(UiLanguage.text("Запуск не удался. Виртуальная машина не ответила за отведённое время."),
                  SystemClock.elapsedRealtime());
            homePanel.setVisibility(View.GONE);
            transitionController.resume();
         }
      });
   }

   private void startProductKdBridge(String token) {
      kdBridge().serve(token);
   }

   private void stopProductKdBridge() {
      kdBridge().stop();
   }

   /** The KD bridge is rebuilt per session so a failed run leaves no stale state. */
   private ProductKdBridge kdBridge() {
      ProductKdBridge bridge = this.kdBridge;
      if (bridge == null) {
         bridge = new ProductKdBridge(this, this.getExternalFilesDir((String) null),
               this.getFilesDir(), this.guestMediaFiles, this.frameDecoder,
               this.imagePatches::applyStaged, this::copyFile, this::show);
         this.kdBridge = bridge;
      }
      return bridge;
   }

   private void initializeWindow() {
      UiLanguage.load(this);
      // Android's gesture navigation and the Back key share the same VM-preserving route.
      this.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT, this.navigationBackCallback);
      this.getWindow().setDecorFitsSystemWindows(false);
      this.hideSystemBars();
   }

   private void initializeViewport() {
      this.page = new FrameLayout(this);
      this.page.setBackgroundColor(0xff000000);
      this.frameSurface = new FrameSurfaceView(this);
      this.frameSurface.setInputListener(this.createViewportInput());
      this.page.addView(this.frameSurface, new FrameLayout.LayoutParams(-1, -1));
      this.displaySurfaces = new GuestDisplaySurfaces(this.page, this.frameSurface);
      this.ubuntuDisplay = this.createUbuntuDisplaySession();
      this.windowsSession = this.createWindowsSessionViewport();
      this.status = this.createViewportStatus();
      // Compose owns the visible UI; the Java screens are built detached for
      // their callbacks and the frame surface stays underneath the overlay.
   }

   private TextView createViewportStatus() {
      TextView statusView = new TextView(this);
      statusView.setText("Ready");
      statusView.setTextColor(0xffcccccc);
      statusView.setTextSize(12.0f);
      statusView.setSingleLine(true);
      statusView.setEllipsize(TruncateAt.END);
      statusView.setPadding(16, 8, 16, 8);
      statusView.setBackgroundColor(0x99000000);
      return statusView;
   }

   private FrameSurfaceView.InputListener createViewportInput() {
      return new FrameSurfaceView.InputListener() {
         @Override public void onPointer(int x, int y, int action) {
            revealRunningControls();
            onGuestPointer(x, y, action);
         }

         @Override public void onMouseButton(int button, boolean pressed) {
            revealRunningControls();
            displayConnection.send(GuestInput.BUTTON, pressed ? 1 : 0, button, 0);
         }

         @Override public void onScroll(int horizontal, int vertical) {
            revealRunningControls();
            displayConnection.send(GuestInput.SCROLL, 0, horizontal, vertical);
         }

         @Override public void onRelativePointer(int dx, int dy) {
            onGuestRelativePointer(dx, dy);
         }

         @Override public void onPointerCaptureChanged(boolean captured) {
            show(captured ? "Mouse captured. Press Ctrl + Alt + Shift + M to open controls and release it."
                  : "Mouse released.");
            if (sessionControls != null && sessionControls.isOpen()) sessionControls.populate();
         }
      };
   }

   private void initializeFrameDecoder() {
      this.frameDecoder = new ConsoleFrameDecoder(new ConsoleFrameDecoder.Listener() {
         @Override public void onFrame(ConsoleFrameDecoder.Frame frame) {
            observedFrameCount++;
            frameSession.observeGeometry(frame.width, frame.height);
            // Firmware UART frames are not proof that a Linux desktop exists.
            if (selectedProfile == LaunchProfile.LINUX && transition.visible()) return;
            queueFrameForDisplay(frame);
         }

         @Override public void onProtocolError(String message) {}
      });
   }

   @Override protected void onSaveInstanceState(Bundle out) {
      super.onSaveInstanceState(out);
      ProductScreen visibleScreen = this.homePanel.getVisibility() == View.VISIBLE ? this.productScreen : null;
      var state = new ProductNavigationState(visibleScreen, this.workspaceSettingsTab, this.wizardSettingsActive,
            this.createWorkspaceOs, this.draftUbuntuTitle, this.awaitingKeyboardCapture, this.navigation.snapshot());
      state.save(out);
   }

   private void restoreProductNavigation(Bundle savedState) {
      var state = ProductNavigationState.restore(savedState);
      if (state == null) return;
      this.workspaceSettingsTab = state.tab();
      this.wizardSettingsActive = state.wizard();
      this.createWorkspaceOs = state.draftOs();
      this.draftUbuntuTitle = state.draftTitle();
      this.awaitingKeyboardCapture = state.keyboardCapturePending();
      this.navigation.restore(state.history());
      this.renderBackDestination(compatibility.waitingForPermissions() && !isManagedVmRunning()
            ? ProductScreen.COMPATIBILITY : state.screen());
   }

   private void hideSystemBars() {
      WindowInsetsController insets = this.getWindow().getDecorView().getWindowInsetsController();
      if (insets == null) return;
      insets.hide(Type.statusBars() | Type.navigationBars());
      insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
   }

   @Override public void onWindowFocusChanged(boolean focused) {
      super.onWindowFocusChanged(focused);
      this.ubuntuServices.focusClipboard(focused);
      if (focused) this.hideSystemBars();
      else this.guestInput.captureEnded();
   }

   @Override protected void onResume() {
      super.onResume();
      VmKeyboardAccessibilityService.foreground(this);
      if(this.page!=null) this.page.post(() -> {
         this.displaySurfaces.resumeDecoder();
         if (this.desktopHasFocus() && this.selectedProfile == LaunchProfile.WINDOWS) {
            this.applySessionRefreshRate(this.requestedWindowsRefreshHz());
         }
         if(this.awaitingKeyboardCapture) {
            this.awaitingKeyboardCapture=false;
            this.getPreferences(0).edit().putBoolean("linux_system_keyboard_capture",this.keyboardServiceEnabled()).apply();
         }
         if(this.workspaceSettingsView!=null && this.workspaceSettingsView.getParent()==this.homePanel)
            this.workspaceSettingsView.refreshToggles();
         resumePermissionCheck();
      });
   }

   @Override protected void onPause() {
      VmKeyboardAccessibilityService.background(this);
      this.guestInput.releaseKeys();
      super.onPause();
   }

   @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
      super.onConfigurationChanged(configuration);
      this.hideSystemBars();
      if(this.page!=null) this.page.post(() -> {
         this.displaySurfaces.fitMavk();
         this.displaySurfaces.fitEncoded();
         this.updateRuntimeEdgeExclusion();
         this.displaySurfaces.resumeDecoder();
         if (this.desktopHasFocus() && this.selectedProfile == LaunchProfile.WINDOWS) {
            this.applySessionRefreshRate(this.requestedWindowsRefreshHz());
         }
      });
   }

   private boolean desktopHasFocus() {
      return this.frameSession.visible() && this.homePanel.getVisibility() != View.VISIBLE;
   }

   private boolean guestKeyboardAvailable() {
      return this.desktopHasFocus() && this.displayConnection.hasInput()
            && !this.sessionControls.isOpen() && (composeHost == null || !composeHost.drawerVisible());
   }

   private int panelShortcutKey() {
      int saved = this.getPreferences(0).getInt("runtime_panel_shortcut", KeyEvent.KEYCODE_M);
      // Migrate away from KEYCODE_ESCAPE: Samsung One UI PhoneWindowManager reserves Alt+Esc/Ctrl+Alt+Shift+Esc.
      if (saved == KeyEvent.KEYCODE_ESCAPE) return KeyEvent.KEYCODE_M;
      return saved;
   }

   boolean systemKeyboardCaptureActive() {
      return !this.activityDestroyed && this.hasWindowFocus() && this.guestKeyboardAvailable()
            && !this.transition.visible()
            && this.getPreferences(0).getBoolean("linux_system_keyboard_capture", false);
   }

   boolean runtimePanelShortcut(KeyEvent event) {
      return runtimePanelShortcut(event, false, false, false);
   }

   boolean runtimePanelShortcut(KeyEvent event, boolean svcCtrl, boolean svcAlt, boolean svcShift) {
      return false;
   }

   boolean handleAccessibilityPanelShortcut(KeyEvent event) {
      return false;
   }

   void finishCapturedAccessibilityKey(KeyEvent event) {
      if (this.systemKeyboardCaptureActive()) this.dispatchKeyEvent(event);
      else this.guestInput.accessibilityKeyReleased(event.getKeyCode());
   }

   void releaseSystemKeyboardCapture() {
      this.guestInput.captureEnded();
   }

   private final DisplayConnection displayConnection = new DisplayConnection();
   private final GuestInput guestInput = new GuestInput(this.displayConnection::send);
   private final OnBackInvokedCallback navigationBackCallback = this::handleBackAction;

   @Override protected void onDestroy() {
      this.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(this.navigationBackCallback);
      this.activityDestroyed = true;
      if (this.transitionController != null) this.transitionController.destroyed();
      if (this.diagnosticCommands != null) this.diagnosticCommands.close();
      if (this.windowsSession != null) this.windowsSession.close();
      guestSession.detachUbuntuConsole();
      if (this.displaySurfaces != null) this.displaySurfaces.close();
      if (this.ubuntuServices != null) this.ubuntuServices.close();
      this.guestInput.releaseKeys();
      this.displayConnection.close();
      if (this.composeHost != null) this.composeHost.detach();
      super.onDestroy();
   }

   @Override public boolean dispatchKeyShortcutEvent(KeyEvent event) {
      return this.guestKeyboardAvailable() ? this.dispatchKeyEvent(event) : super.dispatchKeyShortcutEvent(event);
   }

   @Override public boolean dispatchKeyEvent(KeyEvent event) {
      if (event.getAction() == KeyEvent.ACTION_DOWN && this.runtimePanelShortcut(event)) {
         if (this.handleAccessibilityPanelShortcut(event)) {
            android.util.Log.i("UAVF-Keys", "Activity intercepted panel shortcut code=" + event.getKeyCode());
            return true;
         }
      }
      var focus = new GuestInput.Focus(this.guestKeyboardAvailable(), this.desktopHasFocus(), this.transition.visible());
      if (this.guestInput.handleKey(event, focus, this.panelShortcutKey(), this::toggleSessionDrawer)) return true;
      return super.dispatchKeyEvent(event);
   }

   private void toggleSessionDrawer() {
      if (this.composeHost != null) { this.composeHost.toggleDrawer(); return; }
      this.sessionControls.toggle();
   }

   private void onGuestPointer(int x, int y, int action) {
      this.guestInput.pointer(x, y, action, SystemClock.uptimeMillis(), 0L);
   }

   private void onGuestRelativePointer(int dx, int dy) {
      if (!this.frameSession.visible()) return;
      if (this.selectedProfile == LaunchProfile.WINDOWS) {
         this.guestInput.relativePointerRaw(dx, dy);
      } else {
         this.guestInput.relativePointer(dx, dy, this.frameSession.width(), this.frameSession.height());
      }
   }

   private void updateRuntimeEdgeExclusion() {
      if (VERSION.SDK_INT < 29 || this.page == null) return;
      this.edgeGesture.updateExclusion(this.page, this.desktopHasFocus() && this.edgeGestureEnabled());
   }

   private boolean edgeGestureEnabled() {
      return this.getPreferences(0).getBoolean("runtime_edge_gesture", false);
   }

   @Override public boolean dispatchTouchEvent(MotionEvent event) {
      boolean canStart = event.getActionMasked() == MotionEvent.ACTION_DOWN && this.desktopHasFocus()
            && !this.sessionControls.isOpen() && this.edgeGestureEnabled();
      if (this.edgeGesture.onTouch(event, this.page, canStart, this::openDrawerFromEdge)) return true;
      return super.dispatchTouchEvent(event);
   }

   private void openDrawerFromEdge() {
      this.guestInput.releaseKeys();
      if (this.composeHost != null) { this.composeHost.openDrawer(); return; }
      this.sessionControls.open();
   }

   /**
    * Shows a decoded frame, revealing the desktop on the first one after a transition.
    *
    * Frames are numbered per connection, so a frame queued just before a
    * reconnect would otherwise be drawn on top of the new session. The check
    * happens before the surface is touched, not after.
    */
   private void queueFrameForDisplay(ConsoleFrameDecoder.Frame frame) {
      if (!this.transition.acceptsDesktop()) return;
      if (this.frameSession.offer(this.frameSession.connection(), frame.sequence)
            == GuestFrameSession.Accept.STALE) return;
      FrameSurfaceView surface = this.frameSurface;
      if (surface == null) return;
      surface.present(frame);
      if (this.frameSession.visible()) return;
      if (!this.frameRevealPostQueued.compareAndSet(false, true)) return;
      this.runOnUiThread(() -> {
         this.frameRevealPostQueued.set(false);
         if (this.frameSession.visible()) return;
         this.frameSession.markVisible();
         this.completeDesktopTransition();
         this.showRunningDesktop();
      });
   }

   private void resetGuestFrameSurface() {
      if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) {
         this.runOnUiThread(this::resetGuestFrameSurface); return;
      }
      this.displayConnection.begin();
      this.displaySurfaces.close();
      this.ubuntuDisplay.guestReady(false);
      this.frameSession.reset();
      this.guestInput.resetPointer();
      this.frameRevealPostQueued.set(false);
      FrameSurfaceView surface = this.frameSurface;
      if (surface != null) surface.clearFrame();
   }

   public void onBackPressed() {
      if (this.composeHost != null && this.composeHost.handleBack()) return;
      this.handleBackAction();
   }

   private void handleBackAction() {
      if (this.composeHost != null && this.composeHost.handleBack()) return;
      if (this.sessionControls.isOpen()) {
         this.sessionControls.close();
      } else if(this.homePanel.getVisibility()==View.VISIBLE) this.navigateBack();
      else if(!this.isManagedVmRunning())this.finish();
   }

   private void navigateBack() {
      Location previous=this.navigation.back(this.frameSession.visible());
      if(previous==null) {
         if(mainTab(this.productScreen)>0 && this.homePanel.getVisibility()==View.VISIBLE) {
            this.renderBackDestination(ProductScreen.MODE_SELECTION);
            return;
         }
         if(!this.isManagedVmRunning())this.finish();
         return;
      }
      if(previous.screen()==null) {
         this.showRunningDesktop();
         if(previous.drawer())this.sessionControls.open();
         return;
      }
      this.workspaceSettingsTab=previous.settingsTab();
      this.wizardSettingsActive=previous.wizard();
      this.renderBackDestination(previous.screen());
   }

   private void renderBackDestination(ProductScreen screen) {
      this.returningBack = true;
      try {
         this.renderProductScreen(screen);
      } finally {
         this.returningBack = false;
      }
   }

   private boolean isManagedVmRunning() {
      return this.lifecycle.busy() || guestSession.mayBeRunning() || VmRuntimeService.windowsSetupBusy();
   }

   private void addProductControls() {
      this.homePanel = new FrameLayout(this);
      this.uiSink = new FrameLayout(this);
      this.applyWallpaper();
      this.sessionControls = this.createSessionControls();
      this.restoreProfile();
   }

   private SessionControls createSessionControls() {
      return new SessionControls(this, this.uiSink, this.frameSurface, this.displaySurfaces, this.displayConnection,
            this.guestInput, new SessionControls.Host() {
         @Override public boolean frameVisible() { return MainActivity.this.frameSession.visible(); }
         @Override public boolean homeVisible() { return homePanel.getVisibility() == View.VISIBLE; }
         @Override public boolean windows() { return selectedProfile == LaunchProfile.WINDOWS; }
         @Override public boolean vmRunning() { return isManagedVmRunning(); }
         @Override public void preferences(String tab) { openSessionPreferences(tab); }
         @Override public void shutdown() { confirmStopVm(); }
         @Override public boolean canRestart() {
            if (!windows()) return true;
            WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
            return setup != null && !setup.setupEnvironment() && setup.active();
         }
         @Override public void reboot() {
            if (!windows()) {
               guestSession.requestGuestPower(PowerAction.REBOOT);
               return;
            }
            WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
            if (setup != null && !setup.setupEnvironment() && setup.active()) {
               beginRuntimeTransition(RuntimeTransition.Mode.REBOOT);
               new Thread(setup::restartInstalled, "U-AVF-Windows-restart").start();
            }
         }
      });
   }

   private void saveDisplayMode(Mode mode, boolean userChoice) {
      this.displaySettings().select(mode, userChoice, this.isManagedVmRunning());
   }

   private void updatePlasmaInstallState(String next) {
      String previous=this.plasmaInstallState;
      this.plasmaInstallState=next;
      var prefs=this.getPreferences(0);
      boolean pending=prefs.getBoolean(UbuntuWorkspaceMedia.PLASMA_PENDING,false);
      if(previous.equals(next) && !(pending && ("ready".equals(next)||"failed".equals(next))))return;
      this.runOnUiThread(()->{
         if(this.activityDestroyed || !next.equals(this.plasmaInstallState))return;
         if(prefs.getBoolean(UbuntuWorkspaceMedia.PLASMA_PENDING,false)) {
            if("ready".equals(next)) {
               this.saveDisplayMode(Mode.MAVK, false);
               prefs.edit().remove(UbuntuWorkspaceMedia.PLASMA_PENDING).apply();
               this.show("Plasma установлена. Перезапустите Ubuntu.");
            } else if("failed".equals(next)) {
               prefs.edit().remove(UbuntuWorkspaceMedia.PLASMA_PENDING).apply();
               this.show("Plasma installation failed. See Ubuntu installer diagnostics.");
            }
         }
         if(!previous.equals(next) && this.homePanel.getVisibility()==View.VISIBLE &&
               this.productScreen==ProductScreen.VM_SETTINGS && "Display".equals(this.workspaceSettingsTab))
            this.showWorkspaceSettings();
      });
   }

   private void openSessionPreferences(String tab) {
      this.wizardSettingsActive=false;
      this.workspaceSettingsTab=tab;
      this.renderProductScreen(ProductScreen.VM_SETTINGS);
   }

   private void openUbuntuStorage() {
      if(this.isManagedVmRunning() && this.selectedProfile==LaunchProfile.WINDOWS) {
         this.show("Завершите сеанс Windows перед изменением ресурсов Ubuntu.");
         return;
      }
      if(!this.isManagedVmRunning())this.selectProfile(LaunchProfile.LINUX);
      this.openSessionPreferences("Storage");
   }

   private void returnToRunningVm() {
      WindowsSetupRuntime setup=VmRuntimeService.windowsSetup();
      if(setup!=null && setup.retryDisplay()) {
         if(this.windowsSession.viewing(setup)) {
            this.beginRuntimeTransition(RuntimeTransition.Mode.DISPLAY_RECONNECT);
            this.windowsSession.retryDisplay(setup);
         }
         else this.windowsSession.attach(setup);
         return;
      }
      if (!this.frameSession.visible()) {
         if (this.isManagedVmRunning()) {
            if(this.transition.visible())this.transitionController.resume();
            else guestSession.reconnectRunningFrameVmIfPresent();
         } else {
            this.show("There is no running virtual machine to return to.");
         }

      } else {
         this.showRunningDesktop();
      }
   }

   private com.example.winavf.ui.ProductAppearance.Color wallpaperTheme;
   private android.graphics.drawable.Drawable themedWallpaper;

   private void applyWallpaper() {
      var theme=com.example.winavf.ui.ProductAppearance.theme(this);
      if (theme==this.wallpaperTheme) return;
      this.wallpaperTheme=theme;
      var next=ScreenLayout.wallpaper(this);
      this.homePanel.setBackground(next);
      ScreenLayout.fadeWallpaper(next,themedWallpaper);
      themedWallpaper=next;
   }

   private void renderProductScreen(ProductScreen screen) {
      ProductScreen from=this.productScreen;
      boolean wasVisible=this.homePanel.getVisibility()==View.VISIBLE;
      this.renderProductContent(screen);
      this.applyWallpaper();
      boolean betweenTabs=wasVisible && mainTab(from)>=0 && mainTab(this.productScreen)>=0;
      if((!wasVisible || from!=this.productScreen) && !betweenTabs &&
            this.homePanel.getVisibility()==View.VISIBLE && this.homePanel.getChildCount()>0 &&
            android.animation.ValueAnimator.areAnimatorsEnabled()) {
         View content=this.homePanel.getChildAt(this.homePanel.getChildCount()-1);
         com.example.winavf.ui.PageMotion.enter(content,this.returningBack);
      }
      if (this.composeHost != null) this.composeHost.onJavaStateChanged();
   }

   private void renderProductContent(ProductScreen screen) {
      this.sessionControls.dismissIme();
      if (!this.returningBack) {
         this.navigation.opening(screen,
               new Location(this.productScreen, this.workspaceSettingsTab,
                     this.wizardSettingsActive, this.sessionControls.isOpen()),
               this.homePanel.getVisibility()==View.VISIBLE, this.homePanel.getChildCount()>0,
               this.frameSession.visible() && !this.transition.visible());
      }
      switch (screen) {
         case DIAGNOSTICS, DIAGNOSTIC_LOG, DIAGNOSTIC_RUNS -> this.showDiagnosticsScreen(screen);
         case MODE_SELECTION, SYSTEMS, APP_SETTINGS -> this.showMainTabs(screen);
         case ONBOARDING, COMPATIBILITY -> this.showOnboarding(screen);
         case VM_PERMISSION -> this.showAvfPermission();
         case INSTALL_STATUS -> this.showSetupStatus();
         case INSTALL_RECOVERY -> this.showRecovery();
         case VM_SETTINGS -> this.showWorkspaceSettings();
         case INPUT_SETTINGS -> {
            this.wizardSettingsActive = false;
            this.workspaceSettingsTab = "Input";
            this.showWorkspaceSettings();
         }
         case LINUX_HOME, WINDOWS_HOME, CREATE_OS, CREATE_IMAGE, LINUX_SETUP, CREATE_STORAGE, CREATE_REVIEW ->
               this.showWorkspaceScreen(screen);
      }
   }

   private void showAbout() {
      android.content.pm.PackageInfo build=null;
      try { build=getPackageManager().getPackageInfo(getPackageName(),0); }
      catch(android.content.pm.PackageManager.NameNotFoundException ignored) {}
      ProductDialog.about(this,build);
   }

   private void enterProductScreen(ProductScreen screen, boolean replaceContent) {
      this.productScreen = screen;
      this.sessionControls.closeImmediately();
      this.status.setVisibility(View.GONE);
      this.sessionControls.hideButton();
      if (replaceContent) this.homePanel.removeAllViews();
      this.homePanel.setVisibility(View.VISIBLE);
   }

   private void showMainTabs(ProductScreen screen) {
      int previous = mainTab(this.productScreen);
      this.enterProductScreen(screen, false);
      this.productStatus = this.productTabs.show(this.homePanel, previous, mainTab(screen),
            this::renderProductScreen, this.workspaceScreens::mainPageFactory);
   }

   private static int mainTab(ProductScreen screen) {
      return screen == null ? -1 : screen.mainTab();
   }

   private void showAvfPermission() {
      this.enterProductScreen(ProductScreen.VM_PERMISSION, true);
      String prefix="adb shell pm grant "+this.getPackageName()+" android.permission.";
      String manage=prefix+"MANAGE_VIRTUAL_MACHINE", custom=prefix+"USE_CUSTOM_VIRTUAL_MACHINE";
      AvfPermissionScreen view=new AvfPermissionScreen(this,manage,custom,this.hasAvfPermissions(),
            this::navigateBack,()->{
               if(this.hasAvfPermissions()) {
                  this.navigateBack();
                  this.beginCompatibilityCheck();
               } else {
                  ProductDialog.notice(this,"Доступ к виртуализации","Android ещё не предоставил оба разрешения.");
               }
            },()->{
               this.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                     android.content.ClipData.newPlainText("U-AVF",manage+"\n"+custom));
               ProductDialog.notice(this,"Команды скопированы","Выполните обе команды на компьютере, затем проверьте доступ.");
            });
      this.productStatus=view.notice();
      this.homePanel.addView(view,new FrameLayout.LayoutParams(-1,-1));
   }

   private void showRecovery() {
      this.enterProductScreen(ProductScreen.INSTALL_RECOVERY, true);
      boolean disk=this.persistentUbuntuDiskFile().isFile();
      InstallRecoveryScreen recovery=new InstallRecoveryScreen(this,disk,this.isManagedVmRunning(),this::navigateBack,
            ()->this.renderProductScreen(ProductScreen.INSTALL_STATUS),()->{
               if(this.isManagedVmRunning())return;
               this.selectProfile(LaunchProfile.LINUX);
               if(this.isoPresent())this.launchSelectedProfile();
               else this.renderProductScreen(ProductScreen.CREATE_IMAGE);
            },disk?this.ubuntuActions::confirmReinstall:()->this.renderProductScreen(ProductScreen.CREATE_OS),
            this.ubuntuActions::confirmDelete);
      this.productStatus=recovery.notice();
      this.homePanel.addView(recovery,new FrameLayout.LayoutParams(-1,-1));
   }

   private void showWorkspaceScreen(ProductScreen screen) {
      this.enterProductScreen(screen, true);
      if (screen == ProductScreen.WINDOWS_HOME || screen == ProductScreen.LINUX_HOME ||
            screen == ProductScreen.CREATE_STORAGE || screen == ProductScreen.CREATE_REVIEW) {
         this.wizardSettingsActive = false;
      }
      ScreenLayout canvas = this.workspaceScreens.create(screen);
      this.productStatus = canvas.notice();
      this.productStatus.setText("");
      this.homePanel.addView(canvas, new FrameLayout.LayoutParams(-1, -1));
   }

   private WorkspaceScreens createWorkspaceScreens() {
      return new WorkspaceScreens(this, this.ubuntuStorage, this.ubuntuActions, this.windowsSetup, new WorkspaceScreens.Host() {
         public boolean vmRunning() { return isManagedVmRunning(); }
         public boolean windowsSelected() { return selectedProfile == LaunchProfile.WINDOWS; }
         public void selectWindows(boolean windows) { selectProfile(windows ? LaunchProfile.WINDOWS : LaunchProfile.LINUX); }
         public void returnToVm() { returnToRunningVm(); }
         public void launchSelected() { launchSelectedProfile(); }
         public void startMavkLive() {
            new Thread(() -> ubuntuLaunch.startLive(Profile.VIRGL_LINUX_FIRST, true, true),
                  "U-AVF-Mavk-Live").start();
         }
         public void startUbuntu() { startPersistentUbuntu(Request.START_EXISTING); }
         public void resumeUbuntu() { resumeInstalledUbuntuOrOfferRepair(); }
         public WorkspaceConfig config() { return workspaceConfig(); }
         public String displayLabel() { return configuredDisplayLabel(); }
         public String draftTitle() { return draftUbuntuTitle; }
         public void setDraftTitle(String title) { draftUbuntuTitle = title; }
         public void navigate(ProductScreen screen) { renderProductScreen(screen); }
         public void refreshWorkspace(ProductScreen screen) { showWorkspaceScreen(screen); }
         public boolean currentWindowsPage(View view) {
            return !activityDestroyed && productScreen == ProductScreen.WINDOWS_HOME && view.getParent() == homePanel;
         }
         public void back() { navigateBack(); }
         public void settings(String tab) { openSessionPreferences(tab); }
         public void wizardSettings() {
            wizardSettingsActive = true;
            workspaceSettingsTab = "Performance";
            renderProductScreen(ProductScreen.VM_SETTINGS);
         }
         public void pickWindowsIso() { openWindowsIsoPicker(); }
         public void pickLiveIso() { isoPicker.open(GuestIsoPicker.Target.UBUNTU_LIVE); }
         public void openUbuntuStorage() { MainActivity.this.openUbuntuStorage(); }
         public void refreshAppSettings() { showMainTabs(ProductScreen.APP_SETTINGS); }
         public void refreshAppearance() {
            if (activityDestroyed) return;
            applyWallpaper();
            if (productScreen==ProductScreen.APP_SETTINGS && homePanel.getVisibility()==View.VISIBLE)
               showMainTabs(ProductScreen.APP_SETTINGS);
         }
         public void about() { showAbout(); }
         public void contact() { showDeveloperContact(); }
         public void privacy() { showPrivacy(); }
         public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private void beginCompatibilityCheck() {
      if (this.compatibility.running()) {
         this.renderProductScreen(ProductScreen.COMPATIBILITY);
         return;
      }
      if (this.isManagedVmRunning() || VmLifecycle.compatibilityProbeActive()) {
         ProductDialog.notice(this, "Проверка устройства", "Сначала завершите текущий сеанс VM.");
         return;
      }
      if (this.productScreen == ProductScreen.ONBOARDING && !this.compatibility.sharingDecided()) {
         this.compatibility.confirmFirstRun();
      } else {
         this.renderProductScreen(ProductScreen.COMPATIBILITY);
      }
   }

   private void onCompatibilityChanged() {
      if (this.productScreen == ProductScreen.COMPATIBILITY ||
            this.productScreen == ProductScreen.ONBOARDING && this.compatibility.running()) {
         this.renderProductScreen(ProductScreen.COMPATIBILITY);
      }
   }

   private void showOnboarding(ProductScreen screen) {
      boolean pageChanged=this.productScreen!=screen;
      if(!pageChanged && screen==ProductScreen.COMPATIBILITY && this.compatibility.running()
            && this.compatibilityViewRunning && this.compatibilityView!=null && this.compatibilityView.getParent()==this.homePanel) {
         this.compatibility.bind(this.compatibilityView);
         return;
      }
      this.enterProductScreen(screen, true);
      ScreenLayout canvas;
      if(screen==ProductScreen.ONBOARDING) {
         canvas=new WelcomeScreen(this,this::beginCompatibilityCheck,
            this::showPrivacy, index -> {
               UiLanguage.select(this, index);
               renderProductScreen(ProductScreen.ONBOARDING);
            });
      } else {
         this.compatibilityViewRunning=this.compatibility.running();
         this.compatibilityView=new CompatibilityScreen(this,this.compatibility.running(),this.compatibility.status(),
               this.hasAvfPermissions(), this.compatibility.sharing(), this.compatibility::setSharing, this.compatibility::start,
               this::finishOnboarding,
               this::navigateBack,this::skipCompatibilityCheck,this::showAvfPermissionInstructions,
               ()->this.renderProductScreen(ProductScreen.DIAGNOSTICS));
         this.compatibility.bind(this.compatibilityView);
         canvas=this.compatibilityView;
      }
      this.productStatus=canvas.notice();this.homePanel.addView(canvas,new FrameLayout.LayoutParams(-1,-1));
   }

   private void skipCompatibilityCheck() {
      if(this.compatibility.running())return;
      ProductDialog.show(this,"Skip compatibility test?",
         "This device will remain unverified. You can open the dashboard and repeat the test from Diagnostics. Required VM permissions and image integrity checks still apply.",
         "Continue unverified",false,this::finishOnboarding);
   }

   private void finishOnboarding() {
      compatibility.clearPermissionRetry();
      getPreferences(0).edit().putBoolean("first_run_complete",true).apply();
      renderProductScreen(ProductScreen.MODE_SELECTION);
   }

   private static String boundedReportText(String value,int max) {return value==null?"":value.substring(0,Math.min(max,value.length()));}
   private void showSetupStatus() {
      this.enterProductScreen(ProductScreen.INSTALL_STATUS, true);
      InstallStatusScreen setup=new InstallStatusScreen(this,this.isoPresent(),() -> {
         if(this.frameSession.visible())this.returnToRunningVm();
         else this.renderProductScreen(this.persistentUbuntuDiskFile().isFile()
               ? ProductScreen.LINUX_HOME : ProductScreen.CREATE_IMAGE);
      },this::navigateBack,() -> this.renderProductScreen(ProductScreen.DIAGNOSTICS));
      this.homePanel.addView(setup,new FrameLayout.LayoutParams(-1,-1));
      this.productStatus=setup.notice();
      Runnable state=new Runnable() {
         @Override public void run() {
            if(activityDestroyed || productScreen!=ProductScreen.INSTALL_STATUS || setup.getParent()!=homePanel)return;
            boolean disk=persistentUbuntuDiskFile().isFile();
            setup.state(lifecycle.install(),disk,disk && getPreferences(0).getBoolean("ubuntu_installed_runtime_ready",false),frameSession.visible());
            setup.postDelayed(this,800);
         }
      };
      state.run();
      new Thread(() -> {
         File report=new File(this.getExternalFilesDir(null),UBUNTU_PERSISTENT_REPORT_NAME);String value=IoUtil.readTail(report,16384);
         this.runOnUiThread(() -> {if(this.productScreen==ProductScreen.INSTALL_STATUS && setup.getParent()==this.homePanel)
            setup.partitionAudit(this.persistentUbuntuDiskFile().isFile() && value.contains("DISK_GPT_AUDIT=PASS"));});
      },"U-AVF-ubuntu-install-status").start();
   }

   private void resumeInstalledUbuntuOrOfferRepair() { this.ubuntuLaunch.resumeOrRepair(); }

   private File persistentUbuntuDiskFile() {
      return this.ubuntuStorage.disk();
   }

   private void startPersistentUbuntu(Request request) { this.ubuntuLaunch.startPersistent(request, Installer.DEFAULT); }

   private void startPersistentUbuntu(Request request, Installer installer) { this.ubuntuLaunch.startPersistent(request, installer); }

   private UbuntuLaunchFlow createUbuntuLaunchFlow() {
      return new UbuntuLaunchFlow(this, this.lifecycle, this.transition, this.ubuntuStorage, this.guestMediaFiles,
            this.displayConnection, new UbuntuLaunchFlow.Host() {
         public boolean running() { return isManagedVmRunning(); }
         public boolean mayBeRunning() { return guestSession.mayBeRunning(); }
         public void reconnect() { guestSession.reconnectRunningFrameVmIfPresent(); }
         public void beginBoot() {
            selectedProfile = LaunchProfile.LINUX;
            beginRuntimeTransition(RuntimeTransition.Mode.BOOT);
         }
         public void bootCancelled() {
            transition.dismiss();
            transitionController.hideOverlay();
            renderProductScreen(ProductScreen.MODE_SELECTION);
         }
         public void resetFrame() { resetGuestFrameSurface(); }
         public void showBootStatus(String message) {
            runOnUiThread(() -> {
               homePanel.setVisibility(View.GONE);
               status.setVisibility(View.VISIBLE);
               status.setText(message);
            });
         }
         public void updateBootText(String message) { status.setText(message); }
         public void showLiveFailure() {
            renderProductScreen(productScreen == ProductScreen.SYSTEMS ? ProductScreen.SYSTEMS
                  : isoPresent() ? ProductScreen.LINUX_HOME : ProductScreen.LINUX_SETUP);
         }
         public void showHandoffFailure(String message) {
            renderProductScreen(ProductScreen.LINUX_HOME);
            MainActivity.this.show(message);
         }
         public Object launch(Object configuration, String consoleLog) throws Exception {
            return guestSession.launchUbuntuVm(configuration, consoleLog);
         }
         public void attachDisplay(Object vm) { startUbuntuFrameBridge(vm); }
         public void requestRepair() { ubuntuActions.confirmInstall(true); }
         public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private void showWorkspaceSettings() {
      this.enterProductScreen(ProductScreen.VM_SETTINGS, true);
      this.homePanel.bringToFront();
      boolean windows=!this.wizardSettingsActive && this.selectedProfile==LaunchProfile.WINDOWS;
      int tab=Math.max(0,java.util.Arrays.asList(WorkspaceSettingsScreen.TABS).indexOf(this.workspaceSettingsTab));
      int previousTab=this.workspaceSettingsPreviousTab;
      this.workspaceSettingsPreviousTab=-1;
      WorkspaceSettingsScreen view=new WorkspaceSettingsScreen(this,windows,tab,previousTab,this::navigateBack,
            next->this.openWorkspaceSettingsTab(WorkspaceSettingsScreen.TABS[next]));
      this.workspaceSettingsView=view;
      this.productStatus=view.notice();
      this.homePanel.addView(view,new FrameLayout.LayoutParams(-1,-1));
      if (!windows) {
         this.ubuntuSettingsTabs.bind(view, tab, this.persistentUbuntuDiskFile(), this.availablePlasmaInstallState());
      }
   }

   private String availablePlasmaInstallState() {
      boolean canInstall = this.isManagedVmRunning() && !this.wizardSettingsActive
            && this.getPreferences(0).getBoolean("linux_current_boot_installed", false)
            && !"unavailable".equals(this.plasmaInstallState);
      return canInstall ? this.plasmaInstallState : null;
   }

   private UbuntuSettingsTabs createUbuntuSettingsTabs() {
      return new UbuntuSettingsTabs(this, new UbuntuSettingsTabs.Host() {
         @Override public boolean running() { return isManagedVmRunning(); }

         @Override public boolean keyboardCaptureEnabled() { return MainActivity.this.keyboardCaptureEnabled(); }

         @Override public void toggleKeyboardCapture() { toggleSystemKeyboardCapture(); }

         @Override public void clipboardPreferenceChanged() { ubuntuServices.syncClipboard(); }


         @Override public void refresh(WorkspaceSettingsScreen view) {
            if (view == workspaceSettingsView && view.getParent() == homePanel
                  && productScreen == ProductScreen.VM_SETTINGS) showWorkspaceSettings();
         }

         @Override public void installPlasma() { ubuntuServices.requestPlasmaInstall(); }

         @Override public void expandStorage() { ubuntuActions.showExpansion(); }

         @Override public void showStorageRecovery() { renderProductScreen(ProductScreen.INSTALL_RECOVERY); }

         @Override public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private void openWorkspaceSettingsTab(String tab) {
      if(this.workspaceSettingsTab.equals(tab))return;
      this.workspaceSettingsPreviousTab=java.util.Arrays.asList(WorkspaceSettingsScreen.TABS).indexOf(this.workspaceSettingsTab);
      this.workspaceSettingsTab=tab;
      this.showWorkspaceSettings();
   }

   private boolean keyboardServiceEnabled() {
      var manager=this.getSystemService(android.view.accessibility.AccessibilityManager.class);
      if(manager==null)return false;
      android.content.ComponentName expected=new android.content.ComponentName(this,VmKeyboardAccessibilityService.class);
      for(var info:manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
         var service=info.getResolveInfo().serviceInfo;
         if(expected.equals(new android.content.ComponentName(service.packageName,service.name)))return true;
      }
      return false;
   }

   private boolean keyboardCaptureEnabled() {
      return this.getPreferences(0).getBoolean("linux_system_keyboard_capture",false)
            && this.keyboardServiceEnabled()
            && VmKeyboardAccessibilityService.connected();
   }

   private void toggleSystemKeyboardCapture() {
      if(this.keyboardCaptureEnabled()) {
         this.getPreferences(0).edit().putBoolean("linux_system_keyboard_capture",false).apply();
         this.releaseSystemKeyboardCapture();
      } else if(this.keyboardServiceEnabled() && VmKeyboardAccessibilityService.connected()) {
         this.getPreferences(0).edit().putBoolean("linux_system_keyboard_capture",true).apply();
      } else {
         this.awaitingKeyboardCapture=true;
         if (this.keyboardServiceEnabled() && !VmKeyboardAccessibilityService.connected()) {
            this.show(UiLanguage.text("Служба клавиатуры не подключена (переключите OpenAVF VM keyboard в настройках)."));
         }
         this.startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
      }
   }

   private String releaseVersionLabel() {
      try {
         android.content.pm.PackageInfo info = this.getPackageManager().getPackageInfo(this.getPackageName(), 0);
         return boundedReportText(info.versionName + "/" + info.getLongVersionCode(), 64);
      } catch (android.content.pm.PackageManager.NameNotFoundException error) {
         return "unknown";
      }
   }

   private void showPrivacy() {
      ProductDialog.privacy(this);
   }

   private void showDeveloperContact() {
      ProductDialog.contact(this,()->renderProductScreen(ProductScreen.DIAGNOSTICS),()->{
         try {
            startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://github.com/dt0-imsyu/U-AVF/issues")));
         } catch (android.content.ActivityNotFoundException absent) {
            ProductDialog.notice(this,"Связь с разработчиком","Браузер не найден.");
         }
      });
   }

   private void showAvfPermissionInstructions() {
      var commands=new java.util.ArrayList<String>();
      for (String name : new String[]{"android.permission.MANAGE_VIRTUAL_MACHINE",
                                      "android.permission.USE_CUSTOM_VIRTUAL_MACHINE"}) {
         if (checkSelfPermission(name)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            commands.add("adb shell pm grant "+getPackageName()+" "+name);
      }
      if (!commands.isEmpty()) ProductDialog.permissions(this,String.join("\n",commands));
   }

   private void onCompatibilityPermissionFailure() {
      if(productScreen!=ProductScreen.COMPATIBILITY || isFinishing()) return;
      if(hasAvfPermissions()) resumePermissionCheck();
      else showAvfPermissionInstructions();
   }

   private void resumePermissionCheck() {
      if(!activityDestroyed && productScreen==ProductScreen.COMPATIBILITY && compatibility.waitingForPermissions()
            && !compatibility.running() && !isManagedVmRunning() && hasAvfPermissions()) compatibility.start();
   }

   private WorkspaceConfig workspaceConfig() {
      return new WorkspaceConfig(this.getPreferences(0).getInt("linux_ram_gib",4),
         this.getPreferences(0).getBoolean("linux_one_cpu",false),
         this.displaySettings().resolution(Mode.FALLBACK));
   }

   private DisplaySettings displaySettings() {
      return new DisplaySettings(this.getPreferences(0));
   }

   private Mode configuredDisplayMode() {
      return this.displaySettings().selected(() -> MavkRuntimeAssets.isBundled(this));
   }

   private String configuredDisplayLabel() {
      return this.displayConfig(this.configuredDisplayMode()).resolution().replace('x','×');
   }

   private WorkspaceConfig displayConfig(Mode mode) {
      if (mode == Mode.FALLBACK) return this.workspaceConfig();
      var prefs = this.getPreferences(0);
      return new WorkspaceConfig(prefs.getInt("linux_ram_gib", 4),
            prefs.getBoolean("linux_one_cpu", false), this.displaySettings().resolution(mode));
   }

   private void showDiagnosticsScreen(ProductScreen screen) {
      this.enterProductScreen(screen, true);
      var canvas = this.diagnosticScreens.create(screen);
      this.productStatus = canvas.notice();
      this.homePanel.addView(canvas, new FrameLayout.LayoutParams(-1, -1));
   }

   private void recordObservedRuntimeEvents() {
      this.diagnostics.observe(this.transition, this.selectedProfile == LaunchProfile.WINDOWS);
   }

   private DiagnosticsScreens createDiagnosticsScreens() {
      return new DiagnosticsScreens(this, this.diagnostics, this.compatibility, this.ubuntuStorage,
            this.windowsSetup, new DiagnosticsScreens.Host() {
         public void observeRuntime() { recordObservedRuntimeEvents(); }
         public boolean hasPermissions() { return hasAvfPermissions(); }
         public boolean guestConnected() {
            return selectedProfile != LaunchProfile.WINDOWS && ubuntuServices.connected();
         }
         public boolean frameVisible() { return MainActivity.this.frameSession.visible(); }
         public String version() { return releaseVersionLabel(); }
         public String displayLabel() { return configuredDisplayLabel(); }
         public void checkCompatibility() { beginCompatibilityCheck(); }
         public void back() { navigateBack(); }
         public void navigate(ProductScreen screen) { renderProductScreen(screen); }
         public void desktop() { showRunningDesktop(); }
         public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private boolean isoPresent() {
      return UbuntuIsoImport.present(this.getExternalFilesDir(null));
   }

   private boolean hasAvfPermissions() {
      return VERSION.SDK_INT < 31 || this.checkSelfPermission("android.permission.MANAGE_VIRTUAL_MACHINE") == 0 && this.checkSelfPermission("android.permission.USE_CUSTOM_VIRTUAL_MACHINE") == 0;
   }

   /**
    * Starts the boot/shutdown overlay.
    *
    * Callers include the VM launch thread, so the transition state is set here
    * (it carries the timestamp) while every view touch is moved to the UI thread.
    */
   private void beginRuntimeTransition(RuntimeTransition.Mode mode) {
      this.transitionController.begin(mode);
      this.runOnUiThread(() -> {
         if (this.activityDestroyed) return;
         this.sessionControls.closeImmediately();
         this.guestInput.releaseKeys();
         this.homePanel.setVisibility(8);
         this.sessionControls.hideButton();
         this.status.setVisibility(8);
         if (this.composeHost != null) this.composeHost.onJavaStateChanged();
      });
   }

   /** Reveals the guest desktop, or restarts the overlay tick while it is still up. */
   private void showRunningDesktop() {
      if (this.transitionController.visible()) {
         this.transitionController.resume();
         return;
      }
      this.runOnUiThread(() -> {
         if (this.activityDestroyed) return;
         this.transitionController.hideOverlay();
         this.sessionControls.closeImmediately();
         this.homePanel.setVisibility(8);
         this.status.setVisibility(8);
         this.updateRuntimeEdgeExclusion();
         this.sessionControls.revealButton();
         if (this.composeHost != null) {
            this.composeHost.bringToFront();
            this.composeHost.onJavaStateChanged();
         }
      });
   }

   /**
    * Completes the boot transition once a real guest frame has been shown.
    *
    * This runs on the frame path, which can be several times per second, so the
    * transition state is claimed exactly once here; the controller then only
    * schedules the reveal.
    */
   private void completeDesktopTransition() {
      if (!this.transitionController.desktopReached()) return;
      this.recordDesktopHistory();
   }

   /** Records when the desktop appeared so the workspace can report it later. */
   private void recordDesktopHistory() {
      String sessionOs = this.selectedProfile == LaunchProfile.WINDOWS ? "windows" : "ubuntu";
      android.content.SharedPreferences.Editor history = this.getPreferences(0).edit()
            .putLong(this.transition.events().containsKey("Windows setup frame") ? "last_setup_windows"
                  : "windows".equals(sessionOs) ? "last_display_windows" : "last_desktop_ubuntu",
                  System.currentTimeMillis());
      if ("ubuntu".equals(sessionOs)) {
         history.putString("last_desktop_graphics_ubuntu",
               this.displaySurfaces.renderer() != null ? "Mavk · кадр показан"
                     : this.displaySurfaces.decoder() != null ? "H.264 · кадр показан" : "Кадр показан");
      }
      history.apply();
   }

   private void revealRunningControls() {
      this.sessionControls.revealButton();
   }

   private void confirmStopVm() {
      WindowsSetupRuntime setup=VmRuntimeService.windowsSetup();
      if(setup!=null && setup.active()) {
         ProductDialog.show(this,"Windows Setup","Это отключит питание VM. По возможности сначала завершите работу в Windows.",
               "Force",true,()->requestWindowsStop(setup));
         return;
      }
      String os=this.selectedProfile==LaunchProfile.WINDOWS?"Windows":"Ubuntu";
      ProductDialog.show(this,UiLanguage.format("Завершить работу %s?",os),"Сохраните открытые документы перед завершением сеанса.","Завершить",false,() -> {
         this.sessionControls.closeImmediately();
         (new Thread(this::stopSelectedProfile, "U-AVF-stop-confirmed")).start();
      });
   }

   private void requestWindowsStop(WindowsSetupRuntime setup) {
      if (VmRuntimeService.windowsSetup()!=setup) return;
      if (setup.active()) {
         beginRuntimeTransition(RuntimeTransition.Mode.SHUTDOWN);
         transition.event("Shutdown requested","Windows stop confirmed in U-AVF",android.os.SystemClock.elapsedRealtime());
         transitionController.refresh();
      }
      int gen = transition.generation();
      new Thread(setup::stop,"U-AVF-Windows-stop").start();
      uiHandler.postDelayed(() -> {
         if (!activityDestroyed && VmRuntimeService.windowsSetup() == setup && VmRuntimeService.windowsSetupBusy()
               && transition.generation() == gen) {
            Log.w("UAVF-lifecycle", "Windows stop watchdog fired after 5s; forcing reset");
            forceStopWindowsNow(setup);
         }
      }, 5_000L);
   }

   private void forceStopWindowsNow(WindowsSetupRuntime setup) {
      new Thread(() -> {
         try {
            if (setup != null) setup.stop();
         } catch (Throwable err) {
            Log.w("UAVF-lifecycle", "Windows forced stop error", err);
         }
         VmRuntimeService.forceReleaseWindows(this, setup);
         runOnUiThread(() -> {
            if (activityDestroyed) return;
            if (windowsSession != null) windowsSession.close();
            if (displaySurfaces != null) displaySurfaces.close();
            displayConnection.close();
            frameSession.reset();
            sessionControls.closeImmediately();
            if (composeHost != null) composeHost.setDrawerOpen(false);
            transition.dismiss();
            transitionController.hideOverlay();
            renderProductScreen(ProductScreen.MODE_SELECTION);
            if (composeHost != null) composeHost.onJavaStateChanged();
         });
      }, "U-AVF-Windows-force-stop").start();
   }

   private void openUbuntuIsoPicker() {
      this.isoPicker.open(GuestIsoPicker.Target.UBUNTU_INSTALL);
   }

   private static final int COMPONENT_IMPORT_REQUEST = 21831;
   private String pendingComponentImportId = "";

   public void composePickComponentArchive(String componentId) {
      this.pendingComponentImportId = componentId == null ? "" : componentId;
      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      try {
         startActivityForResult(intent, COMPONENT_IMPORT_REQUEST);
      } catch (android.content.ActivityNotFoundException | SecurityException error) {
         show("Could not open archive picker: " + IoUtil.rootMessage(error));
      }
   }

   @Override
   protected void onActivityResult(int requestCode, int resultCode, Intent result) {
      super.onActivityResult(requestCode, resultCode, result);
      if (resultCode != RESULT_OK || result == null || result.getData() == null) return;

      if (requestCode == DiagnosticsScreens.EXPORT_REQUEST) {
         this.diagnosticScreens.export(result.getData());
      } else if (requestCode == COMPONENT_IMPORT_REQUEST) {
         String targetId = this.pendingComponentImportId;
         this.pendingComponentImportId = "";
         if (this.composeHost != null) {
            this.composeHost.onComponentArchivePicked(result.getData(), targetId);
         } else {
            com.example.winavf.components.ComponentManager.get(this).importLocalArchive(
                  result.getData(), targetId, null, this::show);
         }
      } else {
         this.isoPicker.accept(requestCode, result.getData());
      }
   }

   private void openWindowsIsoPicker() {
      this.isoPicker.open(GuestIsoPicker.Target.WINDOWS_INSTALL);
   }

   private WindowsSessionViewport windowsSession;

   private void startPreparedWindowsSetup(WindowsSetupRuntime.Boot boot) {
      if(this.isManagedVmRunning() || VmLifecycle.compatibilityProbeActive())return;
      if(!this.hasAvfPermissions()) {
         this.show(UiLanguage.text("Для запуска нужны разрешения AVF."));
         return;
      }
      try {
         if(VmRuntimeService.startWindowsSetup(this,boot))this.windowsSession.attach(VmRuntimeService.windowsSetup());
      } catch(RuntimeException error) {
         ProductDialog.notice(this,"Windows Setup",rootMessage(error));
      }
   }

   private WindowsSessionViewport createWindowsSessionViewport() {
      return new WindowsSessionViewport(this, this.uiHandler, this.transition, this.displaySurfaces,
            this.frameSurface, this.displayConnection, this.guestInput, new WindowsSessionViewport.Host() {
         @Override public void selectWindows() { selectedProfile = LaunchProfile.WINDOWS; }
         @Override public void begin(RuntimeTransition.Mode mode) { beginRuntimeTransition(mode); }
         public void refreshTransition() { MainActivity.this.transitionController.refresh(); }
         @Override public void showWorkspace() {
            applySessionRefreshRate(0);
            renderProductScreen(ProductScreen.WINDOWS_HOME);
            transitionController.hideOverlay();
         }
         @Override public boolean frameVisible() { return MainActivity.this.frameSession.visible(); }
         @Override public void frameLost() { frameSession.reset(); }
         @Override public void geometry(int width, int height) {
            frameSession.observeGeometry(width, height);
         }
         @Override public void present(int width, int height) {
            applySessionRefreshRate(requestedWindowsRefreshHz());
            frameSurface.setEncodedMode(true, width, height);
            frameSession.markVisible();
            completeDesktopTransition();
            showRunningDesktop();
         }
      });
   }

   int requestedWindowsRefreshHz() {
      return this.getPreferences(0).getInt("windows_refresh_hz", 120) >= 90 ? 120 : 60;
   }

   public void applySessionRefreshRate(int requestedHz) {
      this.runOnUiThread(() -> {
         if (this.activityDestroyed || this.getWindow() == null) return;
         android.view.WindowManager.LayoutParams attrs = this.getWindow().getAttributes();
         int targetModeId = 0;
         float targetRate = 0f;
         if (requestedHz >= 60) {
            android.view.Display display = this.getDisplay();
            if (display != null) {
               android.view.Display.Mode current = display.getMode();
               android.view.Display.Mode best = null;
               float bestDiff = Float.MAX_VALUE;
               for (android.view.Display.Mode mode : display.getSupportedModes()) {
                  if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()) {
                     float diff = Math.abs(mode.getRefreshRate() - requestedHz);
                     if (diff < bestDiff) {
                        bestDiff = diff;
                        best = mode;
                     }
                  }
               }
               if (best != null) {
                  targetModeId = best.getModeId();
                  targetRate = best.getRefreshRate();
               } else {
                  targetRate = requestedHz;
               }
            } else {
               targetRate = requestedHz;
            }
         }
         if (attrs.preferredDisplayModeId != targetModeId || attrs.preferredRefreshRate != targetRate) {
            attrs.preferredDisplayModeId = targetModeId;
            attrs.preferredRefreshRate = targetRate;
            this.getWindow().setAttributes(attrs);
            android.util.Log.i("UAVF-Refresh", "Window preferredDisplayModeId=" + targetModeId
                  + " preferredRefreshRate=" + targetRate + " (requested=" + requestedHz + " Hz)");
         }
         if (requestedHz >= 60 && this.displaySurfaces != null && this.displaySurfaces.renderer() != null) {
            this.displaySurfaces.renderer().setRefreshHz(requestedHz);
         }
      });
   }

   private void onUbuntuIsoImported(GuestIsoPicker.Target target) {
      this.runOnUiThread(()->{
         if(this.activityDestroyed)return;
         if(target == GuestIsoPicker.Target.UBUNTU_LIVE) {
            if(this.productScreen==ProductScreen.SYSTEMS && !this.isManagedVmRunning())
               this.workspaceScreens.showLiveSession();
         } else if(!this.isManagedVmRunning()) {
            this.selectProfile(LaunchProfile.LINUX);
            this.renderProductScreen(this.productScreen==ProductScreen.CREATE_IMAGE?ProductScreen.CREATE_IMAGE:ProductScreen.LINUX_HOME);
         }
      });
   }

   /** Converts density-independent pixels to physical pixels. */
   private int dp(int value) {
      return (int)((float)value * this.getResources().getDisplayMetrics().density + 0.5F);
   }

   private void restoreProfile() {
      var preferences = this.getPreferences(0);
      boolean previouslySelected = preferences.contains("launch_profile");
      String storedProfile = preferences.getString("launch_profile", LaunchProfile.LINUX.name());
      this.selectedProfile = LaunchProfile.WINDOWS.name().equals(storedProfile)
            ? LaunchProfile.WINDOWS : LaunchProfile.LINUX;

      this.compatibility.restore();
      boolean onboardingComplete=preferences.getBoolean("first_run_complete",false);
      boolean waitingForPermissions=this.compatibility.waitingForPermissions();
      if (!onboardingComplete && (previouslySelected ||
            !waitingForPermissions && preferences.contains("compatibility_avf_status"))) {
         preferences.edit().putBoolean("first_run_complete",true).apply();
         onboardingComplete=true;
      }
      this.renderProductScreen(waitingForPermissions && !isManagedVmRunning() ? ProductScreen.COMPATIBILITY
            : onboardingComplete ? ProductScreen.MODE_SELECTION : ProductScreen.ONBOARDING);
   }

   @Override public android.content.SharedPreferences getPreferences(int mode) {
      return workspacePreferences(this, mode);
   }

   static android.content.SharedPreferences workspacePreferences(Context context, int mode) {
      // Retain the original preferences file even when Android delivers a launcher alias.
      String name=MainActivity.class.getName();
      String prefix=context.getPackageName()+".";
      return context.getSharedPreferences(name.startsWith(prefix)?name.substring(prefix.length()):name,mode);
   }

   private void selectProfile(LaunchProfile profile) {
      this.selectedProfile = profile;
      this.getPreferences(0).edit().putString("launch_profile", profile.name()).apply();
      this.show(profile == LaunchProfile.WINDOWS ? "Windows mode selected." : "Linux mode selected.");
   }

   private void launchSelectedProfile() {
      if (guestSession.mayBeRunning() || this.isManagedVmRunning()) {
         this.show("A VM is already running. Stop it before launching another profile.");
         return;
      }
      if (this.selectedProfile == LaunchProfile.WINDOWS) {
         new Thread(() -> this.diagnosticLaunches.startWindows(DiagnosticVmLaunches.WindowsProbe.BOOT), "WinAVF-ui-windows-start").start();
         return;
      }
      if (!this.isoPresent()) {
         this.show("Choose the official Ubuntu 24.04.5 ARM64 image first.");
         this.openUbuntuIsoPicker();
         return;
      }
      new Thread(this::startUbuntuLive, "WinAVF-ui-linux-start").start();
   }

   private void stopSelectedProfile() {
      guestSession.requestGuestPower(PowerAction.SHUTDOWN);
   }

   private boolean skipDiskValidation() {
      return this.getPreferences(0).getBoolean("skip_disk_validation", false);
   }

   @Override public void onNewIntent(Intent intent) {
      super.onNewIntent(intent);
      this.setIntent(intent);
      Log.i("UAVF-H264", "New intent: encoded=" + intent.getBooleanExtra("encoded_display_probe", false));
      if (!this.windowsSetup.handleFirmwareControl(intent, this.lifecycle))
         this.diagnosticCommands.handle(intent);
      this.handleRemoteTestIsoIntent(intent);
      this.resumePermissionCheck();
   }

   private void startUbuntuLive() { this.ubuntuLaunch.startLive(Profile.VIRGL_LINUX_FIRST, true); }

   private void startUbuntuLive(Profile profile) { this.ubuntuLaunch.startLive(profile, false); }


   private UbuntuDisplaySession createUbuntuDisplaySession() {
      return new UbuntuDisplaySession(this, this.uiHandler, this.lifecycle, this.transition, this.displaySurfaces,
            this.frameSurface, this.displayConnection, this.guestInput, new UbuntuDisplaySession.Host() {
         @Override public void connectServices(Object guest) {
            ubuntuServices.connect(guest);
         }

         @Override public boolean reconnectAllowed() {
            return !activityDestroyed && guestSession.mayBeRunning() && !guestSession.stopRequested();
         }

         @Override public boolean frameVisible() { return MainActivity.this.frameSession.visible(); }

         @Override public boolean displayFocused() {
            return desktopHasFocus() && !sessionControls.isOpen() && !transition.visible();
         }

         @Override public void presentSurface(int width, int height, Runnable fit) {
            presentUbuntuSurface(width, height, fit);
         }

         @Override public void presentRawFrame(ConsoleFrameDecoder.Frame frame) {
            frameSession.observeGeometry(frame.width, frame.height);
            queueFrameForDisplay(frame);
         }

         @Override public void mavkDisconnected(Object guest) {
            onMavkDisplayDisconnected(guest);
         }

         @Override public void show(String message) { MainActivity.this.show(message); }
      });
   }

   private void startUbuntuFrameBridge(Object vm) {
      if (!this.activityDestroyed) this.ubuntuDisplay.start(vm);
   }

   private void onMavkDisplayDisconnected(Object vm) {
      boolean wasVisible = this.frameSession.visible();
      this.frameSession.reset();
      if (!guestSession.mayBeRunning() || !this.lifecycle.owns(vm) || !this.transition.acceptsDesktop()) return;
      if (wasVisible || !this.transition.visible()) this.beginRuntimeTransition(RuntimeTransition.Mode.DISPLAY_RECONNECT);
      this.transition.failure(UiLanguage.text("Сеанс Ubuntu всё ещё работает. Mavk потерял вывод изображения."),
            SystemClock.elapsedRealtime());
      this.transitionController.resume();
   }

   private void presentUbuntuSurface(int width, int height, Runnable fit) {
      this.completeDesktopTransition();
      this.frameSession.observeGeometry(width, height);
      fit.run();
      this.frameSurface.setEncodedMode(true, width, height);
      if (!this.frameSession.visible()) {
         frameSession.markVisible();
         this.showRunningDesktop();
      }
   }

   private void hideStoppedGuestControls() {
      this.sessionControls.closeImmediately();
      this.sessionControls.hideButton();
   }

   private ProductScreen stoppedWorkspaceScreen(boolean temporary) {
      if (this.selectedProfile == LaunchProfile.WINDOWS) return ProductScreen.WINDOWS_HOME;
      if (temporary) return ProductScreen.SYSTEMS;
      return this.persistentUbuntuDiskFile().isFile() ? ProductScreen.LINUX_HOME : ProductScreen.LINUX_SETUP;
   }

   private File copyFile(File source, File target, long expectedBytes, boolean force) throws IOException {
      return GuestMediaFiles.copy(source, target, expectedBytes, force,
            () -> this.show("Copying Windows setup medium into app-private storage…"));
   }

   /** Surfaces a status line. Serial noise is recorded but never shown. */
   public void show(String message) {
      this.runOnUiThread(() -> {
         this.currentNotice = message;
         if (this.composeHost != null) {
            if (message.startsWith("VM error:") || message.startsWith("Plasma") ||
                  message.startsWith("Ubuntu передаёт") || message.startsWith("Включён резервный") ||
                  message.startsWith("Compatibility report")) {
               this.composeHost.notifyUser(UiLanguage.text(message));
            }
            return;
         }
         if(message.startsWith("SERIAL:") || message.startsWith("Writing complete VM serial log") || message.startsWith("Console closed:")) {
            return;
         }
         if (this.productStatus != null && this.homePanel != null && this.homePanel.getVisibility() == 0) {
            this.productStatus.setText(UiLanguage.text(message));
         }

         this.status.setText(message);
         if (!this.frameSession.visible()) {
            this.status.setVisibility(0);
         }


      });
   }

   private enum LaunchProfile {
      WINDOWS,
      LINUX
   }
   // ---------------- Compose bridge helpers (read-only state + intents) ----------------

   public void composeNavigate(String screen) { this.renderProductScreen(ProductScreen.valueOf(screen)); }
   public String composeTransitionOperation() { return transition.operation().name(); }
   public String composeTransitionDetail() { return transition.detail(); }
   public boolean composeTransitionWaiting() {
      return transition.waiting(SystemClock.elapsedRealtime(), this.selectedProfile == LaunchProfile.WINDOWS);
   }
   public boolean composeCanForceStop() { return this.isManagedVmRunning(); }
   public boolean composeTransitionStorageError() {
      return transition.mode() == RuntimeTransition.Mode.ERROR && RuntimeTransition.isStorageFailure(transition.detail());
   }
   public void composeTransitionWait() {
      transition.keepWaiting(SystemClock.elapsedRealtime());
      if (this.composeHost != null) this.composeHost.onJavaStateChanged();
   }
   public void composeTransitionStop() {
      if (this.selectedProfile == LaunchProfile.WINDOWS) {
         WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
         if (setup != null && VmRuntimeService.windowsSetupBusy()) this.requestWindowsStop(setup);
      } else if (this.transition.operation() == RuntimeTransition.Mode.DISPLAY_RECONNECT) {
         this.sessionControls.closeImmediately();
         new Thread(this::stopSelectedProfile, "OpenAVF-stop-confirmed").start();
      } else {
         this.beginRuntimeTransition(RuntimeTransition.Mode.SHUTDOWN);
         this.guestSession.stopBoot();
      }
   }
   public void composeTransitionDismiss() {
      this.transition.dismiss();
      this.transitionController.hideOverlay();
      this.renderProductScreen(ProductScreen.MODE_SELECTION);
   }
   public void composeTransitionReport() {
      this.sendRuntimeFailure(this.selectedProfile == LaunchProfile.WINDOWS, this.transition.operation(), this.transition.detail());
      this.transition.dismiss();
      this.transitionController.hideOverlay();
      this.renderProductScreen(ProductScreen.MODE_SELECTION);
   }
   public boolean composeMouseCaptured() { return frameSurface.isPointerCaptured(); }
   public void composeCaptureMouse(boolean capture) {
      if (capture && desktopHasFocus()) frameSurface.capturePointer();
      else frameSurface.releaseCapturedPointer();
   }
   public boolean composeHotkeys() { return keyboardCaptureEnabled(); }
   public void composeToggleHotkeys() { toggleSystemKeyboardCapture(); }

   private Object fpsSource;
   private long fpsSince, fpsFrames;
   private int sampledFps = -1;
   public int composeFps(boolean enabled) {
      var renderer = displaySurfaces.renderer();
      if (!enabled || renderer != null) {
         fpsSource = null;
         return enabled ? renderer.measuredFps() : -1;
      }
      var decoder = displaySurfaces.decoder();
      Object source = decoder == null ? frameSurface : decoder;
      long count = decoder == null ? frameSurface.rawFrames() : decoder.renderedFrames();
      long now = SystemClock.elapsedRealtime();
      if (source != fpsSource || count < fpsFrames || now - fpsSince >= 850) {
         sampledFps = source == fpsSource && count >= fpsFrames && now > fpsSince
               ? Math.round(1000f * (count - fpsFrames) / (now - fpsSince)) : -1;
         fpsSince = now;
         fpsSource = source;
         fpsFrames = count;
      }
      return sampledFps;
   }
   public boolean composeRunning() { return isManagedVmRunning(); }
   public boolean composeFrameVisible() { return frameSession.visible(); }
   public boolean composeProductVisible() { return homePanel.getVisibility() == View.VISIBLE; }
   public boolean composeWindowsSelected() { return selectedProfile == LaunchProfile.WINDOWS; }
   public String composeProductScreen() { return productScreen.name(); }
   public String composeWorkspaceTab() { return workspaceSettingsTab; }
   public boolean composeHasUbuntuDisk() { return persistentUbuntuDiskFile().isFile(); }
   public File composeUbuntuDiskFile() { return persistentUbuntuDiskFile(); }
   public File composeWindowsDiskFile() {
      try { return WindowsSetupDisk.workspace(this).toFile(); } catch (RuntimeException error) { return null; }
   }
   public boolean composeHasWindowsDisk() { File f = composeWindowsDiskFile(); return f != null && f.isFile(); }
   public boolean composeWindowsDiskReady() {
      try { return this.windowsSetup.diskReady(); } catch (RuntimeException error) { return false; }
   }
   public boolean composeWindowsIsoSelected() {
      try { return this.windowsSetup.isoSelected(); } catch (RuntimeException error) { return false; }
   }
   public boolean composeHasUbuntuIso() { return isoPresent(); }
   public boolean composeUbuntuIsoLoading() { return GuestIsoPicker.isImportingUbuntu(); }
   public float composeUbuntuIsoProgress() { return GuestIsoPicker.ubuntuImportProgress(); }
   public boolean composeWindowsIsoLoading() {
      try { return this.windowsSetup.checkingIso(); } catch (RuntimeException error) { return false; }
   }
   public com.example.winavf.windows.WindowsIsoMetadata.IsoMetadata composeWindowsIsoMetadata() {
      try { return this.windowsSetup.isoMetadata(); } catch (RuntimeException error) { return null; }
   }
   public String composeWindowsIsoDisplayName() {
      try { return this.windowsSetup.selectedIsoDisplayName(); } catch (RuntimeException error) { return ""; }
   }
   public void composeEnsureWindowsIsoMetadata() {
      try { this.windowsSetup.ensureIsoMetadataLoaded(); } catch (RuntimeException ignored) {}
   }
   public boolean composeWindowsPreparing() {
      try { return this.windowsSetup.preparing(); } catch (RuntimeException error) { return false; }
   }
   public String composeWindowsPrepPhase() {
      try {
         var p = this.windowsSetup.progress().phase();
         return p == null ? "" : p.name();
      } catch (RuntimeException error) { return ""; }
   }
   public String composeWindowsPrepError() {
      try { return this.windowsSetup.progress().error(); } catch (RuntimeException error) { return ""; }
   }
   public boolean composeWindowsHybridActive() {
      try { return this.windowsSetup.hybridFlowActive(); } catch (RuntimeException error) { return false; }
   }
   public void composeClearWindowsHybrid() {
      try { this.windowsSetup.clearHybridFlow(); } catch (RuntimeException ignored) {}
   }
   public void composeCancelWindowsHybrid() {
      try { this.windowsSetup.cancelHybridPreparation(); } catch (RuntimeException ignored) {}
   }
   private static void cleanupTemporaryLiveCache(Context app) {
      File root = app.getFilesDir();
      File liveDir = new File(root, "frame-bridge-test-payload");
      if (!liveDir.exists()) return;
      try {
         long freeBefore = root.getUsableSpace();
         IoUtil.deleteTree(root, liveDir);
         Log.i("UAVF-Storage", "Cleared temporary Ubuntu Live cache; reclaimed="
                 + Math.max(0L, root.getUsableSpace() - freeBefore) + " bytes");
      } catch (IOException error) {
         Log.w("UAVF-Storage", "Could not clear temporary Ubuntu Live cache", error);
      }
   }
   WindowsSetupRuntime composeWindowsRuntime() {
      return VmRuntimeService.windowsSetup();
   }
   public void composeStartHybridWindowsInstall(com.example.winavf.windows.WindowsWorkspaceConfig.Config config) {
      this.composeSelectWorkspace(true);
      this.windowsSetup.startHybridInstall(config);
   }
   public void composeExpandWindowsDisk(int newDiskSizeGib, Runnable onDone, java.util.function.Consumer<String> onError) {
      this.windowsSetup.expandDisk(newDiskSizeGib, onDone, onError);
   }
   public int[] composeHostDisplayMetrics() {
      int w = 1920, h = 1080, maxHz = 60;
      try {
         android.view.Display display = this.getDisplay();
         if (display != null) {
            android.view.Display.Mode mode = display.getMode();
            if (mode != null) {
               w = Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight());
               h = Math.min(mode.getPhysicalWidth(), mode.getPhysicalHeight());
            }
            for (android.view.Display.Mode m : display.getSupportedModes()) {
               int r = Math.round(m.getRefreshRate());
               if (r > maxHz) maxHz = r;
            }
         }
      } catch (RuntimeException ignored) {}
      return new int[]{w, h, maxHz};
   }
   private void handleRemoteTestIsoIntent(Intent intent) {
      if (intent == null) return;
      boolean debugRemote = (this.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            && this.getPackageName().endsWith(".remote");
      if (!debugRemote) return;
      String path = intent.getStringExtra("test_windows_iso_path");
      if (path != null && !path.isEmpty()) {
         intent.removeExtra("test_windows_iso_path");
         File f = new File(path);
         if (f.isFile() && f.canRead()) {
            this.windowsSetup.selectIso(android.net.Uri.fromFile(f));
         }
      }
   }
   public boolean composeHasAvfPermissions() { return hasAvfPermissions(); }
   public boolean composeTransitionVisible() { return transition.visible(); }
   public String composeTransitionMode() { return transition.mode().name(); }
   public java.util.Map<String,String> composeTransitionEvents() { return transition.events(); }
   public boolean composeCompatibilityRunning() { return compatibility.running(); }
   public String composeCompatibilityStatus() { return compatibility.status().name(); }
   public String[] composeCompatibilityResults() {
      int n = com.example.winavf.diagnostics.CompatibilityChecks.LABELS.size();
      String[] out = new String[n];
      for (int i = 0; i < n; i++) out[i] = compatibility.check(i);
      return out;
   }
   public String composeVersionLabel() { return releaseVersionLabel(); }
   public void composeSetWorkspaceTab(String tab) { this.workspaceSettingsTab = tab; this.renderProductScreen(ProductScreen.VM_SETTINGS); }
   public void composePickLiveIso() { this.isoPicker.open(GuestIsoPicker.Target.UBUNTU_LIVE); }
   public void composePickUbuntuIso() { this.openUbuntuIsoPicker(); }
   public void composePickWindowsIso() { this.openWindowsIsoPicker(); }
   public void composeClipboardPreferenceChanged() { this.ubuntuServices.syncClipboard(); }

   public void composeSelectWorkspace(boolean windows) {
      LaunchProfile profile = windows ? LaunchProfile.WINDOWS : LaunchProfile.LINUX;
      this.selectedProfile = profile;
      this.getPreferences(0).edit().putString("launch_profile", profile.name()).apply();
   }

   /** Mirrors the real per-OS workspace home actions (open/resume/launch). */
   public void composeOpenWorkspace(boolean windows) {
      boolean vmRunning = this.isManagedVmRunning() || VmLifecycle.compatibilityProbeActive();
      if (windows) {
         var workspace = this.windowsSetup.workspace();
         boolean running = vmRunning && this.selectedProfile == LaunchProfile.WINDOWS;
         if (running) { this.returnToRunningVm(); return; }
         if (vmRunning) { this.show("Stop the running VM before opening another workspace."); return; }
         this.composeSelectWorkspace(true);
         // WindowsSetupFlow discards asynchronous disk checks after leaving WINDOWS_HOME.
         this.enterProductScreen(ProductScreen.WINDOWS_HOME, true);
         boolean chooseIso = workspace.canChooseMedia(vmRunning) && !workspace.isoSelected();
         if (chooseIso || workspace.setupAvailable()) this.windowsSetup.open();
         else if (workspace.isoAvailable()) this.openWindowsIsoPicker();
         else this.launchSelectedProfile();
         return;
      }
      File disk = this.persistentUbuntuDiskFile();
      boolean exists = disk.isFile();
      boolean ready = exists && this.getPreferences(0).getBoolean("ubuntu_installed_runtime_ready", false);
      boolean temporary = this.getPreferences(0).getBoolean("linux_current_boot_temporary", false);
      boolean runningUbuntu = vmRunning && this.selectedProfile == LaunchProfile.LINUX && !temporary;
      if (runningUbuntu) { this.returnToRunningVm(); return; }
      if (vmRunning) { this.show("Stop the running VM before opening another workspace."); return; }
      this.composeSelectWorkspace(false);
      if (ready) new Thread(() -> this.startPersistentUbuntu(Request.START_EXISTING), "OpenAVF-ubuntu-open").start();
      else if (exists) new Thread(() -> this.ubuntuLaunch.resumeOrRepair(), "OpenAVF-ubuntu-resume").start();
      else this.renderProductScreen(this.isoPresent() ? ProductScreen.CREATE_STORAGE : ProductScreen.CREATE_OS);
   }

   public void composeCreateWindows(String title) {
      this.composeSelectWorkspace(true);
      this.getPreferences(0).edit().putString("windows_workspace_title",
            title == null || title.isEmpty() ? "Windows" : title).apply();
      this.renderProductScreen(ProductScreen.WINDOWS_HOME);
      this.windowsSetup.open();
   }

   public void composeCreateUbuntu(String title) {
      this.composeSelectWorkspace(false);
      this.draftUbuntuTitle = title == null ? "" : title;
      this.ubuntuActions.confirmInstall(false);
   }

   public void composeStartLive() { new Thread(this::startUbuntuLive, "OpenAVF-Live").start(); }
   public void composeStop() {
      if (this.composeHost != null) this.composeHost.setDrawerOpen(false);
      this.sessionControls.closeImmediately();
      WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
      if (setup != null && VmRuntimeService.windowsSetupBusy()) {
         if (this.transition.visible() && this.transition.operation() == RuntimeTransition.Mode.SHUTDOWN) {
            this.forceStopWindowsNow(setup);
         } else {
            this.requestWindowsStop(setup);
         }
         return;
      }
      if (this.lifecycle.state() == VmLifecycle.State.STOPPING
            || (this.transition.visible() && this.transition.operation() == RuntimeTransition.Mode.SHUTDOWN)) {
         this.guestSession.forceStopNow();
         return;
      }
      new Thread(this::stopSelectedProfile, "OpenAVF-stop").start();
   }
   public void composeForceStopNow() {
      if (this.composeHost != null) this.composeHost.setDrawerOpen(false);
      this.sessionControls.closeImmediately();
      WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
      if (setup != null && VmRuntimeService.windowsSetupBusy()) {
         this.forceStopWindowsNow(setup);
         return;
      }
      this.guestSession.forceStopNow();
   }
   public void composeBackToRunningVm() { this.returnToRunningVm(); }
   public void composeBack() { this.navigateBack(); }

   public void composeStartCompatibility() {
      if (this.compatibility.running()) return;
      if (this.isManagedVmRunning() || VmLifecycle.compatibilityProbeActive()) {
         this.show("Stop the running VM before starting the compatibility check.");
         return;
      }
      if (!this.compatibility.sharingDecided()) { this.compatibility.confirmFirstRun(); return; }
      this.compatibility.start();
   }

   /** Workspace quick actions: rename / settings / diagnostics / reinstall / delete. */
   public void composeWorkspaceActions(boolean windows) {
      boolean running = this.isManagedVmRunning();
      boolean canModify = !windows && this.ubuntuStorage.disk().isFile() && !running;
      var actions = new java.util.ArrayList<ProductDialog.QuickAction>(java.util.List.of(
            ProductDialog.QuickAction.RENAME, ProductDialog.QuickAction.SETTINGS,
            canModify ? ProductDialog.QuickAction.REINSTALL : ProductDialog.QuickAction.DIAGNOSTICS));
      boolean deletable = false;
      if (windows) {
         try {
            var w = this.windowsSetup.workspace();
            deletable = w.diskExists() || w.isoSelected();
         } catch (RuntimeException ignored) {}
      }
      if (canModify || (windows && !running && deletable)) actions.add(ProductDialog.QuickAction.DELETE);
      String title = this.getPreferences(0).getString(windows ? "windows_workspace_title" : "ubuntu_workspace_title",
            windows ? "Windows" : "Ubuntu");
      ProductDialog.quickMenu(this, title, null, actions, action -> {
         switch (action) {
            case RENAME -> ProductDialog.rename(this, title, name -> {
               this.getPreferences(0).edit().putString(windows ? "windows_workspace_title" : "ubuntu_workspace_title", name).apply();
               this.renderProductScreen(windows ? ProductScreen.WINDOWS_HOME : ProductScreen.LINUX_HOME);
            });
            case SETTINGS -> {
               this.composeSelectWorkspace(windows);
               this.workspaceSettingsTab = "Performance";
               this.renderProductScreen(ProductScreen.VM_SETTINGS);
            }
            case DIAGNOSTICS -> this.renderProductScreen(ProductScreen.DIAGNOSTICS);
            case REINSTALL -> this.ubuntuActions.confirmReinstall();
            case DELETE -> {
               if (windows) this.windowsSetup.confirmReset(false);
               else this.ubuntuActions.confirmDelete();
            }
         }
      });
   }

   /** Dispatches a synthesized key chord through the kernel VHF HID / guest input path. */
   public void composeSendHotkey(String what) {
      if (this.composeHost != null) this.composeHost.setDrawerOpen(false);
      if ("cad".equals(what)) {
         Runnable sendCad = () -> {
            if (GuestInput.tryVhfCtrlAltDel()) return;
            long now = SystemClock.uptimeMillis();
            int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
            GuestInput.Focus focus = new GuestInput.Focus(true, false, false);
            this.guestInput.handleKey(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL, 0, meta), focus, 0, () -> {});
            this.guestInput.handleKey(new KeyEvent(now, now + 40, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_FORWARD_DEL, 0, meta), focus, 0, () -> {});
         };
         if (this.page != null) this.page.postDelayed(sendCad, 80);
         else sendCad.run();
         return;
      }
      final int keyCode; final int meta;
      switch (what) {
         case "winl" -> { keyCode = KeyEvent.KEYCODE_L; meta = KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON; }
         case "alttab" -> { keyCode = KeyEvent.KEYCODE_TAB; meta = KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON; }
         default -> { return; }
      }
      Runnable send = () -> {
         long now = SystemClock.uptimeMillis();
         GuestInput.Focus focus = new GuestInput.Focus(true, false, false);
         this.guestInput.handleKey(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta), focus, 0, () -> {});
         Runnable release = () -> {
            long t = SystemClock.uptimeMillis();
            this.guestInput.handleKey(new KeyEvent(now, t, KeyEvent.ACTION_UP, keyCode, 0, meta), focus, 0, () -> {});
            this.guestInput.releaseKeys();
         };
         if (this.page != null) this.page.postDelayed(release, 45);
         else release.run();
      };
      if (this.page != null) this.page.postDelayed(send, 80);
      else send.run();
   }

   public void composeDrawerStateChanged(boolean open) {
      if (open) {
         this.guestInput.releaseKeys();
         if (this.frameSurface != null && this.frameSurface.isPointerCaptured()) {
            this.frameSurface.releaseCapturedPointer();
         }
      } else if (this.sessionControls != null && this.selectedProfile == LaunchProfile.WINDOWS) {
         this.sessionControls.restoreWindowsAndroidCursor();
      }
   }

   public void composeMinimizeSession() { this.moveTaskToBack(true); }

   public void composeRestartSession() {
      if (this.selectedProfile != LaunchProfile.WINDOWS) {
         this.guestSession.requestGuestPower(PowerAction.REBOOT);
         return;
      }
      WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
      if (setup != null && !setup.setupEnvironment() && setup.active()) {
         this.beginRuntimeTransition(RuntimeTransition.Mode.REBOOT);
         new Thread(setup::restartInstalled, "U-AVF-Windows-restart").start();
      }
   }

}
