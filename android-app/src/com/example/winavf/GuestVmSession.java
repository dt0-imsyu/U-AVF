// Mixed provenance: inherited material retains Apache-2.0.
// Original new U-AVF contributions: see LICENSE_SCOPE.md and LICENSE-UAVF.txt.
// No third-party or previously granted rights are withdrawn.
package com.example.winavf;

import com.example.winavf.ui.ProductDialog;

import static com.example.winavf.IoUtil.rootMessage;

import android.app.Activity;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import com.example.winavf.runtime.RuntimeTransition;
import com.example.winavf.runtime.VmConsole;
import com.example.winavf.runtime.VmLifecycle;
import com.example.winavf.UbuntuWorkspaceMedia.Request;
import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

final class GuestVmSession {
   enum GuestOs { UBUNTU, WINDOWS }

   enum PowerAction {
      SHUTDOWN, REBOOT;

      RuntimeTransition.Mode transitionMode() {
         return this == REBOOT ? RuntimeTransition.Mode.REBOOT : RuntimeTransition.Mode.SHUTDOWN;
      }
   }

   interface Host {
      void attachWindows(WindowsSetupRuntime setup);
      void selectUbuntu();
      GuestOs selectedOs();
      GuestControl control();
      boolean destroyed();
      boolean frameVisible();
      boolean isManagedVmRunning();
      File persistentUbuntuDiskFile();
      ConsoleFrameDecoder frameDecoder();
      void startUbuntuFrameBridge(Object vm);
      void startPersistentUbuntu(Request request);
      void startUbuntuLive();
      void finishHandoff();
      void beginRuntimeTransition(RuntimeTransition.Mode mode);
      void refreshTransition();
      void refreshTransitionView();
      void disconnectGuestControls(String detail);
      void resetGuestFrameSurface();
      void hideStoppedGuestControls();
      void showStoppedWorkspace(boolean temporary);
      void showInstallHandoff();
      void show(String message);
   }

   private final Activity activity;
   private final Handler uiHandler;
   private final VmLifecycle lifecycle;
   private final RuntimeTransition transition;
   private final DiagnosticSerialCapture diagnosticSerial;
   private final Host host;
   private final AtomicBoolean restoringDisplay = new AtomicBoolean();
   private final Object consoleObserverLock = new Object();
   private volatile VmConsole.Observer ubuntuConsoleObserver;
   private volatile boolean ubuntuFrameSession;
   private volatile boolean vmMayBeRunning;
   private volatile boolean userRequestedVmStop;
   private volatile boolean rebootRequested;

   GuestVmSession(Activity activity, Handler uiHandler, VmLifecycle lifecycle, RuntimeTransition transition,
                  DiagnosticSerialCapture diagnosticSerial, Host host) {
      this.activity = activity;
      this.uiHandler = uiHandler;
      this.lifecycle = lifecycle;
      this.transition = transition;
      this.diagnosticSerial = diagnosticSerial;
      this.host = host;
   }

   boolean mayBeRunning() { return vmMayBeRunning; }
   boolean hasFrameGuest() { return ubuntuFrameSession; }
   boolean stopRequested() { return userRequestedVmStop; }

   void attachAndRunDiagnostic(Object vm, String consoleLog) throws Exception {
       attachCallback(vm);
       vmMayBeRunning = true;
       try {
          startConsoleReader(AvfGuest.consoleOutput(vm), consoleLog);
          AvfGuest.run(vm);
       }
       finally { VmRuntimeService.monitor(vm); }
   }

   private void clearGuestRuntime() {
      vmMayBeRunning = false;
      ubuntuFrameSession = false;
      host.resetGuestFrameSurface();
   }

   void reconnectRunningFrameVmIfPresent() {
      if (host.destroyed()) return;
      WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
      if (setup != null && (setup.active() || setup.continueInstalled())) {
         host.attachWindows(setup);
         return;
      }
      if (!restoringDisplay.compareAndSet(false, true)) return;
      new Thread(() -> {
         try {
            Object guest = VmRuntimeService.runningVm();
            if (guest == null) {
               guest = AvfGuest.find(activity, AvfGuest.UBUNTU_VM);
               // AVF keeps stopped configurations across app launches. Observing one
               // as a new VM owner makes the selected workspace look active.
               if (guest != null && !"RUNNING".equals(AvfGuest.state(guest))) return;
            }
            if (host.destroyed()) return;
            if (guest == null) {
               this.lifecycle.reconcile(null, "STOPPED", host.persistentUbuntuDiskFile().isFile());
               return;
            }

             // Attach the retained service owner before querying a fallible status API.
             this.attachCallback(guest);
             VmRuntimeService.monitor(guest);
             String state = AvfGuest.state(guest);
             if (!state.contains("RUN") && !state.contains("START")) {
                return;
             }
             this.lifecycle.reconcile(guest, state, host.persistentUbuntuDiskFile().isFile());

            this.vmMayBeRunning = true;
            this.ubuntuFrameSession = true;
            host.selectUbuntu();
            activity.runOnUiThread(() -> {
               if (!host.destroyed() && !host.frameVisible() && !transition.visible()) {
                  host.beginRuntimeTransition(RuntimeTransition.Mode.DISPLAY_RECONNECT);
               }
            });
            boolean temporary = activity.getPreferences(0).getBoolean("linux_current_boot_temporary", false);
            attachUbuntuConsole(guest, temporary ? "frame-bridge-test-serial.log" : "ubuntu-persistent-serial.log");
            host.startUbuntuFrameBridge(guest);
         } catch (Throwable error) {
            Log.i("U-AVF", "No reconnectable Linux session", error);
         } finally {
            restoringDisplay.set(false);
         }

      }, "U-AVF-reconnect").start();
   }

   private static final long GRACEFUL_SHUTDOWN_TIMEOUT_MS = 4_000L;
   private static final long NO_CONTROL_SHUTDOWN_TIMEOUT_MS = 1_000L;
   private static final long AVF_STOP_CALL_TIMEOUT_MS = 3_000L;
   private static final long AVF_STOP_CONFIRM_TIMEOUT_MS = 2_500L;
   private final AtomicBoolean forceStopping = new AtomicBoolean();

   void requestGuestPower(PowerAction action) {
      if (!host.isManagedVmRunning()) {
         host.show("No running VM.");
         return;
      }
      if (action == PowerAction.SHUTDOWN && lifecycle.state() == VmLifecycle.State.STOPPING) {
         // Repeated Stop press during shutdown immediately cuts power.
         forceStopNow();
         return;
      }
      userRequestedVmStop = true;
      rebootRequested = action == PowerAction.REBOOT;
      lifecycle.stopping();
      host.beginRuntimeTransition(action.transitionMode());
      host.show(rebootRequested ? "Restart requested; waiting for Ubuntu…" : "Stopping: waiting for Ubuntu shutdown…");

      Object owner = lifecycle.owner();
      int generation = transition.generation();
      GuestControl control = host.control();
      boolean hasControl = control != null && control.connected();
      if (hasControl) {
         control.power(rebootRequested, result ->
               activity.runOnUiThread(() -> onPowerResult(owner, generation, result)));
      } else {
         host.show("Guest control unavailable; escalating to forced stop…");
      }
      long timeoutMs = hasControl ? GRACEFUL_SHUTDOWN_TIMEOUT_MS : NO_CONTROL_SHUTDOWN_TIMEOUT_MS;
      uiHandler.postDelayed(() -> {
         if (ownsTransition(owner, generation) && lifecycle.state() == VmLifecycle.State.STOPPING) {
            Log.w("UAVF-lifecycle", "Graceful " + action + " timed out after " + timeoutMs + "ms; forcing AVF stop");
            forceStopNow();
         }
      }, timeoutMs);
   }

   void forceStopNow() {
      if (!forceStopping.compareAndSet(false, true)) return;
      userRequestedVmStop = true;
      if (transition.operation() != RuntimeTransition.Mode.REBOOT) {
         rebootRequested = false;
      }
      lifecycle.stopping();
      if (!transition.visible() || transition.mode() == RuntimeTransition.Mode.ERROR) {
         host.beginRuntimeTransition(RuntimeTransition.Mode.SHUTDOWN);
      }
      new Thread(() -> {
         try {
            forceStopSelectedProfile();
         } finally {
            forceStopping.set(false);
         }
      }, "U-AVF-force-stop").start();
   }

   private boolean ownsTransition(Object owner, int generation) {
      return !host.destroyed() && lifecycle.owns(owner) && transition.generation() == generation;
   }

   private void onPowerResult(Object owner, int generation, String result) {
      if (!ownsTransition(owner, generation) || transition.events().containsKey("VM stopped")) return;
      host.show("Guest power request: " + result);
      long now = SystemClock.elapsedRealtime();
      if ("ACK".equals(result)) {
         transition.event("Power request accepted", "Guest UCTL ACK", now);
         host.refreshTransition();
      } else {
         Log.w("UAVF-lifecycle", "Guest rejected power request (" + result + "); escalating to forced stop");
         transition.event("Power request failed", result + " -> forcing AVF stop", now);
         host.refreshTransition();
         forceStopNow();
      }
   }

   void confirmForceStop(PowerAction action) {
      String title = action == PowerAction.REBOOT ? "Force restart VM?" : "Force stop VM?";
      ProductDialog.show(activity, title,
            "This cuts power without a guest shutdown. Unsaved data may be lost and the guest filesystem may be damaged.",
            "Force", true, () -> {
               rebootRequested = action == PowerAction.REBOOT;
               new Thread(this::forceStopSelectedProfile, "U-AVF-force-stop").start();
            });
   }

   void stopBoot() {
      rebootRequested = false;
      userRequestedVmStop = true;
      new Thread(() -> {
         if (!lifecycle.cancelUnattachedStart()) forceStopSelectedProfile();
      }, "U-AVF-cancel-boot").start();
   }

   private void forceStopSelectedProfile() {
      WindowsSetupRuntime setup = VmRuntimeService.windowsSetup();
      if (setup != null && setup.active()) {
         setup.stop();
         return;
      }
      GuestOs profile = host.selectedOs();
      String name = ubuntuFrameSession || profile == GuestOs.UBUNTU
            ? AvfGuest.UBUNTU_VM : DiagnosticVmConfig.WINDOWS_VM;
      String label = profile == GuestOs.UBUNTU ? "Linux" : "Windows";
      Object vm = null;
      try {
         host.disconnectGuestControls("Force stop requested");
         detachUbuntuConsole();
         vm = AvfGuest.UBUNTU_VM.equals(name) ? VmRuntimeService.runningVm() : null;
         if (vm == null) vm = lifecycle.owner();
         if (vm == null) vm = AvfGuest.find(activity, name);
         if (vm == null) {
            finishForcedReset("NO_RUNNING_VM");
            return;
         }
         this.userRequestedVmStop = true;
         var preferences = activity.getPreferences(0);
         if (!preferences.getBoolean("linux_current_boot_temporary", false)) {
            preferences.edit().putBoolean(UbuntuWorkspaceMedia.HANDOFF_PENDING, false).apply();
         }
         this.lifecycle.stopping();
         final Object targetVm = vm;
         Thread killer = new Thread(() -> {
            try {
               AvfGuest.stop(targetVm);
            } catch (Throwable err) {
               Log.w("UAVF-lifecycle", "AvfGuest.stop() threw", err);
            } finally {
               AvfGuest.close(targetVm);
            }
         }, "U-AVF-vm-kill");
         killer.setDaemon(true);
         killer.start();
         try {
            killer.join(AVF_STOP_CALL_TIMEOUT_MS);
         } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
         }
         // Wait briefly for AVF onStopped callback to complete clean teardown.
         long deadline = SystemClock.elapsedRealtime() + AVF_STOP_CONFIRM_TIMEOUT_MS;
         while (SystemClock.elapsedRealtime() < deadline) {
            if (lifecycle.state() == VmLifecycle.State.STOPPED && VmRuntimeService.runningVm() == null) {
               return;
            }
            try {
               if ("STOPPED".equals(AvfGuest.state(targetVm)) || "DELETED".equals(AvfGuest.state(targetVm))) {
                  break;
               }
            } catch (Throwable ignored) {
               break;
            }
            try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
         }
         if (lifecycle.state() != VmLifecycle.State.STOPPED || VmRuntimeService.runningVm() != null) {
            Log.w("UAVF-lifecycle", "Force stop watchdog releasing " + label + " VM handle");
            VmRuntimeService.forceRelease(activity, targetVm, "FORCE_STOP_TIMEOUT");
            if (lifecycle.state() != VmLifecycle.State.STOPPED) {
               finishForcedReset("FORCE_STOP_TIMEOUT");
            }
         }
      } catch (Throwable error) {
         Log.w("UAVF-lifecycle", "Force stop failed; resetting UI/runtime state", error);
         if (vm != null) VmRuntimeService.forceRelease(activity, vm, "FORCE_STOP_ERROR");
         finishForcedReset("FORCE_STOP_ERROR");
      }
   }

   private void finishForcedReset(String reason) {
      boolean temporary = activity.getPreferences(0).getBoolean("linux_current_boot_temporary", false);
      rebootRequested = false;
      lifecycle.forceResetStopped(reason);
      clearGuestRuntime();
      host.disconnectGuestControls("Forced stop: " + reason);
      if (host.destroyed()) return;
      activity.runOnUiThread(() -> {
         if (host.destroyed()) return;
         host.hideStoppedGuestControls();
         transition.dismiss();
         host.refreshTransitionView();
         host.showStoppedWorkspace(temporary);
      });
   }

   Object launchUbuntuVm(Object config, String consoleLog) throws Exception {
      Object vm = AvfGuest.replaceStopped(activity, AvfGuest.UBUNTU_VM, config);
      synchronized (lifecycle) {
         if (lifecycle.state() == VmLifecycle.State.STOPPING) {
            throw new java.util.concurrent.CancellationException("Ubuntu launch cancelled");
         }
          this.userRequestedVmStop = false;
          this.attachCallback(vm);
          this.vmMayBeRunning = true;
          this.ubuntuFrameSession = true;
          try {
             this.attachUbuntuConsole(vm,consoleLog);
             AvfGuest.run(vm);
          } catch (Exception failure) {
             Log.e("UAVF-lifecycle", "Ubuntu VM run() failed", failure);
             throw failure;
          } finally {
             VmRuntimeService.monitor(vm);
          }
         return vm;
      }
   }

    void attachCallback(Object vm) throws Exception {
       this.lifecycle.attach(vm);
       this.transition.event("Virtual machine created", "AVF VM handle", SystemClock.elapsedRealtime());
       // AVF's service callback must not keep a destroyed Activity alive. The
       // plain lifecycle model still receives errors/stops if its UI was collected.
       WeakReference<GuestVmSession> observer = new WeakReference<>(this);
       VmLifecycle model = lifecycle;
       VmRuntimeService.observe(activity, vm,
             reason -> {
                GuestVmSession session = observer.get();
                if (session != null) session.onGuestStopped(vm, reason);
                else model.stopped(vm, reason);
             }, detail -> {
                GuestVmSession session = observer.get();
                if (session != null) session.onGuestError(vm, detail);
                else model.failed(vm, detail);
             });
    }

    private void onGuestStopped(Object vm, String reason) {
       if (!this.lifecycle.stopped(vm, reason)) return;
       if (host.destroyed()) {
          vmMayBeRunning=false;
          ubuntuFrameSession=false;
          return;
       }
       // DISPLAY_RECONNECT/recreation can clear these UI events. Their absence
       // cannot establish that Linux failed to boot during this VM's lifetime.
       boolean bootEvidenceUnavailable = ubuntuFrameSession && !userRequestedVmStop && !rebootRequested
             && !transition.events().containsKey("Linux kernel")
             && !"STOP_REASON_REBOOT".equals(reason);
       boolean unknownCause = reason.startsWith("AVF_STATUS_");
       String stopNotice = unknownCause ? "VM stopped; AVF stop cause is unknown." : "VM stopped.";
       if (bootEvidenceUnavailable)
          stopNotice += " Linux boot evidence is unavailable for this display session; check the VM console log.";
       recordUbuntuTerminal("VM_TERMINAL reason=" + reason + " cause="
             + (unknownCause ? "unknown" : reason) + " bootEvidence="
             + (bootEvidenceUnavailable ? "unavailable" : "not_assessed"));
       String evidence = unknownCause ? "AVF status confirmed exit; stop cause unknown: " + reason
             : "AVF onStopped: " + reason;
      this.transition.event("VM stopped", evidence, SystemClock.elapsedRealtime());
      Log.i("U-AVF-lifecycle", "Stopped: " + reason);
      host.disconnectGuestControls("Disconnected: " + reason);
      boolean restart = this.rebootRequested
            || (!this.userRequestedVmStop && "STOP_REASON_REBOOT".equals(reason));
      if (restart && this.transition.mode() != RuntimeTransition.Mode.REBOOT) {
         host.beginRuntimeTransition(RuntimeTransition.Mode.REBOOT);
         this.transition.event("VM stopped", evidence, SystemClock.elapsedRealtime());
      }
      this.rebootRequested = false;

      var prefs = activity.getPreferences(0);
      boolean temporary = prefs.getBoolean("linux_current_boot_temporary", false);
      boolean ubuntu = ubuntuFrameSession;
      boolean installing = ubuntu && !temporary && !this.userRequestedVmStop
            && prefs.getBoolean(UbuntuWorkspaceMedia.HANDOFF_PENDING, false)
            && !prefs.getBoolean(UbuntuWorkspaceMedia.HANDOFF_ATTEMPTED, false);
      this.clearGuestRuntime();
      if (installing) {
         this.lifecycle.install(VmLifecycle.Install.FINALIZING);
         prefs.edit().putBoolean(UbuntuWorkspaceMedia.HANDOFF_ATTEMPTED, true).apply();
         activity.runOnUiThread(() -> {
            host.showInstallHandoff();
            host.show("Install session ended; checking the persistent boot handoff.");
         });
         new Thread(host::finishHandoff, "U-AVF-install-handoff").start();
         return;
      }
      if (restart && ubuntu) {
         int generation = this.transition.generation();
         host.show("Ubuntu reboot: reconnecting the workspace…");
         this.uiHandler.postDelayed(() -> {
            if (host.destroyed() || this.transition.generation() != generation || host.isManagedVmRunning()) return;
            new Thread(() -> {
               if (!temporary && prefs.getBoolean(UbuntuWorkspaceMedia.INSTALLED_READY, false)) {
                  host.startPersistentUbuntu(Request.START_EXISTING);
               } else {
                  host.startUbuntuLive();
               }
            }, "U-AVF-reboot-handoff").start();
         }, 500);
         return;
      }

      int generation = this.transition.generation();
      activity.runOnUiThread(() -> {
         host.hideStoppedGuestControls();
         host.refreshTransitionView();
         this.uiHandler.postDelayed(() -> {
            if (host.destroyed() || this.transition.generation() != generation) return;
            this.transition.dismiss();
            host.refreshTransitionView();
            host.showStoppedWorkspace(temporary);
         }, 450);
      });
       host.show(stopNotice);
   }

    private void onGuestError(Object vm, String detail) {
       if (!this.lifecycle.failed(vm, detail)) return;
       recordUbuntuTerminal("VM_ERROR detail=" + detail);
       if (host.destroyed()) return;
      this.transition.failure(detail, SystemClock.elapsedRealtime());
      host.disconnectGuestControls("Disconnected: VM error");
       activity.runOnUiThread(() -> {
          host.refreshTransition();
       });
       host.show("VM error: " + detail + ". Waiting for AVF to confirm the VM stopped.");
   }

   private void recordUbuntuTerminal(String detail) {
      Log.e("UAVF-lifecycle", detail);
      File reports = activity.getExternalFilesDir(null);
      if (reports == null) reports = activity.getFilesDir();
      try (var output = new java.io.FileOutputStream(new File(reports, "ubuntu-vm-launch-diagnostics.txt"), true)) {
         output.write(("elapsedRealtimeMs=" + SystemClock.elapsedRealtime() + " stage=" + detail
               .replace('\n', ' ').replace('\r', ' ') + "\n").getBytes(StandardCharsets.UTF_8));
      } catch (Exception error) {
         Log.w("UAVF-lifecycle", "Cannot append VM terminal diagnostics", error);
      }
   }

   private void attachUbuntuConsole(Object vm,String filename) throws Exception {
      synchronized(this.consoleObserverLock) {
         if(host.destroyed())return;
         var observer=new VmConsole.Observer() {
            @Override public void onBytes(byte[] bytes,int length) {
               if(ubuntuConsoleObserver!=this || host.destroyed() || !lifecycle.owns(vm))return;
               host.frameDecoder().feed(bytes,0,length);
               transition.serial(transition.generation(),new String(bytes,0,length,StandardCharsets.UTF_8),
                     SystemClock.elapsedRealtime());
            }
            @Override public void onFailure(Exception failure) {
               if(ubuntuConsoleObserver==this && !host.destroyed())
                  Log.w("UAVF-Console","Managed Ubuntu console closed",failure);
            }
         };
         this.ubuntuConsoleObserver=observer;
         File reports=activity.getExternalFilesDir(null);
         if(reports==null)reports=activity.getFilesDir();
         VmRuntimeService.ubuntuConsole().attach(vm,()->AvfGuest.consoleOutput(vm),new File(reports,filename),observer);
      }
   }

   void detachUbuntuConsole() {
      synchronized(this.consoleObserverLock) {
         VmRuntimeService.ubuntuConsole().detach(this.ubuntuConsoleObserver);
         this.ubuntuConsoleObserver=null;
      }
   }

   void startConsoleReader(InputStream stream, String filename) {
      Object owner = lifecycle.owner();
      File log = new File(activity.getExternalFilesDir(null), filename);
      this.diagnosticSerial.start(stream, log, host.frameDecoder(), chunk -> {
         if (lifecycle.owns(owner)) {
            this.transition.serial(this.transition.generation(), chunk, SystemClock.elapsedRealtime());
         }
      }, host::show);
   }

}
