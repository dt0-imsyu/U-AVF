package com.example.winavf;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import com.example.winavf.runtime.VmConsole;
import com.example.winavf.runtime.VmLifecycle;
import com.example.winavf.runtime.VmStopConfirmation;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;

/** Keeps the AVF-owning process foreground while its user-started VM runs.
 * Display Surfaces belong to the Activity and can be replaced independently. */
public final class VmRuntimeService extends Service {
    private static volatile Object activeVm;
    private static volatile WindowsSetupRuntime windowsSetup;
    private static final VmConsole ubuntuConsole = new VmConsole();
    private static final VmStopConfirmation stopConfirmation = new VmStopConfirmation();
    private static Consumer<String> stoppedListener, errorListener;
    private static Object observedVm;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private boolean mavkPinned;
    private final ServiceConnection mavkKeepAliveConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {}
        @Override public void onServiceDisconnected(ComponentName name) {}
    };

    static WindowsSetupRuntime windowsSetup() { return windowsSetup; }
    static VmConsole ubuntuConsole() { return ubuntuConsole; }

    static synchronized boolean startWindowsSetup(Context context, WindowsSetupRuntime.Boot boot) {
        if (activeVm != null || windowsSetupBusy()) return false;
        WindowsSetupRuntime candidate = new WindowsSetupRuntime(context, boot);
        windowsSetup = candidate;
        try {
            context.startForegroundService(new Intent(context, VmRuntimeService.class));
            return true;
        } catch (RuntimeException failure) {
            windowsSetup = null;
            throw failure;
        }
    }

    static boolean windowsSetupBusy() {
        WindowsSetupRuntime setup=windowsSetup;
        return setup!=null && (setup.active() || setup.continueInstalled() || setup.hasRetainedVm());
    }

    private void runWindowsSetup(WindowsSetupRuntime setup) {
        setup.start(() -> handler.post(() -> {
            if (windowsSetup != setup || !setup.continueInstalled()) return;
            WindowsSetupRuntime installed = new WindowsSetupRuntime(
                    this, WindowsSetupRuntime.Boot.INSTALLED, setup.restarting());
            windowsSetup = installed;
            runWindowsSetup(installed);
        }));
    }

    /** The running handle belongs to the service, not a recreated Activity's manager. */
    static Object runningVm() {
        // Unknown/error/stop-requested is still owned until positively stopped.
        return activeVm;
    }

    static synchronized void keepAlive(Context context,Object vm) {
        if (windowsSetupBusy())
            throw new IllegalStateException("Windows Setup already has an active owner");
        Object running=runningVm();
        if(running!=null && running!=vm)throw new IllegalStateException("A workspace already has a running owner");
        boolean newlyAssigned = (running != vm);
        stopConfirmation.attach(vm);
        activeVm=vm;
        VmLifecycle.retainRuntimeOwner(vm);
        try {
            context.startForegroundService(new Intent(context,VmRuntimeService.class));
        } catch (RuntimeException failure) {
            if (newlyAssigned) {
                activeVm = null;
                stopConfirmation.stopped(vm);
                VmLifecycle.releaseRuntimeOwner(vm);
            } else {
                stopConfirmation.arm(vm);
            }
            throw failure;
        }
    }

    static synchronized void observe(Context context,Object vm,Consumer<String> stopped,
                                     Consumer<String> error) throws Exception {
        boolean fresh=observedVm!=vm;
        keepAlive(context.getApplicationContext(),vm);
        stoppedListener=stopped;
        errorListener=error;
        if (fresh) {
            Context app=context.getApplicationContext();
            try {
                AvfGuest.observe(vm,ForkJoinPool.commonPool(),
                        reason -> confirmedStop(app,vm,reason),
                        detail -> reportError(vm,detail));
                observedVm=vm;
            } catch (Exception failure) {
                // Registration failure does not prove that the VM is stopped.
                stopConfirmation.arm(vm);
                throw failure;
            }
        }
    }

    static synchronized void monitor(Object vm) { stopConfirmation.arm(vm); }

    private static void reportError(Object vm,String detail) {
        Consumer<String> listener;
        synchronized (VmRuntimeService.class) {
            listener=activeVm==vm ? errorListener : null;
        }
        if (listener!=null) {
            android.util.Log.e("UAVF-lifecycle","AVF error; ownership retained: "+detail);
            listener.accept(detail);
        }
    }

    private static void confirmedStop(Context context,Object vm,String reason) {
        Consumer<String> listener;
        synchronized (VmRuntimeService.class) {
            if (activeVm!=vm || !stopConfirmation.stopped(vm)) return;
            listener=stoppedListener;
            // Release only after callback/status confirmation; UI need not be alive.
            ended(context,vm);
        }
        // Do not hold the service lock while entering the Activity's lifecycle lock.
        if (listener!=null) listener.accept(reason);
    }

    /** Forced release when AVF stop/close timed out on a frozen VM. */
    static void forceRelease(Context context, Object vm, String reason) {
        Consumer<String> listener;
        Object target;
        synchronized (VmRuntimeService.class) {
            target = (vm != null && activeVm == vm) ? vm : activeVm;
            if (target == null) return;
            stopConfirmation.stopped(target);
            listener = stoppedListener;
            ended(context.getApplicationContext(), target);
        }
        if (listener != null) listener.accept(reason);
    }

    static synchronized void forceReleaseWindows(Context context, WindowsSetupRuntime setup) {
        if (windowsSetup == setup || setup == null) {
            windowsSetup = null;
            if (activeVm == null) {
                context.getApplicationContext().stopService(new Intent(context.getApplicationContext(), VmRuntimeService.class));
            }
        }
    }

    static synchronized void clearStoppedWindows() {
        if (windowsSetup != null && !windowsSetupBusy()) {
            windowsSetup = null;
        }
    }

    private static synchronized void ended(Context context,Object vm) {
        if(activeVm==vm) {
            activeVm=null;
            VmLifecycle.releaseRuntimeOwner(vm);
            stoppedListener=null;
            errorListener=null;
            observedVm=null;
            context.stopService(new Intent(context,VmRuntimeService.class));
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("vm_runtime","Running workspace",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,
            new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification notification=new Notification.Builder(this,"vm_runtime")
            .setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("OpenAVF workspace active")
            .setContentText("Your workspace keeps running in the background. Tap to return.")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build();
        startForeground(4055,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        try {
            mavkPinned = bindService(new Intent(this, MavkDisplayService.class), mavkKeepAliveConn,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT | Context.BIND_ABOVE_CLIENT);
        } catch (RuntimeException ignored) {
            mavkPinned = false;
        }
        handler.postDelayed(check,1000);
    }

    private final Runnable check=new Runnable() {
        public void run() {
            if (windowsSetupBusy()) {
                handler.postDelayed(this,2000);
                return;
            }
            if (windowsSetup != null && !windowsSetupBusy()) {
                windowsSetup = null;
            }
            Object vm=activeVm;
            if(vm==null) {stopSelf();return;}
            try {
                String reason=stopConfirmation.status(vm,AvfGuest.state(vm),
                        android.os.SystemClock.elapsedRealtime());
                if (reason!=null) confirmedStop(VmRuntimeService.this,vm,reason);
            } catch(Exception error) {
                stopConfirmation.observationFailure(vm);
                android.util.Log.w("U-AVF-runtime","Could not query VM state",error);
            }
            handler.postDelayed(this,1000);
        }
    };

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        WindowsSetupRuntime setup = windowsSetup;
        if (setup != null && setup.active()) runWindowsSetup(setup);
        // Never resurrect or auto-boot a workspace following process death.
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        if (mavkPinned) {
            mavkPinned = false;
            try { unbindService(mavkKeepAliveConn); } catch (RuntimeException ignored) {}
        }
        WindowsSetupRuntime setup = windowsSetup;
        if (setup != null) setup.stop();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) {return null;}
}
