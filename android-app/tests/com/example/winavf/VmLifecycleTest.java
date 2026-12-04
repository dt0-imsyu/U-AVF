package com.example.winavf;

import com.example.winavf.runtime.VmLifecycle;
public final class VmLifecycleTest {
    private static void check(boolean value) { if(!value) throw new AssertionError(); }
    public static void main(String[] args) {
        VmLifecycle model=new VmLifecycle(); Object old=new Object(),current=new Object();
        check(model.beginStart()); check(!model.beginStart());
        model.attach(old); model.reconcile(old,"RUNNING",true);
        check(model.state()==VmLifecycle.State.RUNNING);
        model.stopping(); model.reconcile(old,"RUNNING",true);
        check(model.state()==VmLifecycle.State.STOPPING);
        check(model.stopped(old,"STOP_REASON_SHUTDOWN"));
        check(!model.stopped(old,"duplicate stop"));
        check(!model.failed(old,"late error"));
        check(model.beginStart()); model.attach(current);
        check(!model.stopped(old,"stale"));
        model.reconcile(current,"RUNNING",true); check(model.busy());
        check(!model.beginCompatibilityProbe());
        model.failed(current,"real error"); check(model.busy());
        check(!model.beginStart()); check(!model.beginStorageMutation());
        model.reconcile(current,"RUNNING",true); check(model.busy());
        check(!model.failed(current,"real error"));
        check(!model.failed(current,"second error callback"));
        model.stopping();
        check(!model.failed(current,"duplicate after stop request"));
        check(model.stopped(current,"late stop"));
        check(!model.stopped(current,"duplicate stop"));
        model.reconcile(null,"STOPPED",true); check(model.state()==VmLifecycle.State.READY);
        model.reconcile(null,"",false); check(model.state()==VmLifecycle.State.NOT_CONFIGURED);
        model.reconcile(current,"unexpected",true); check(model.state()==VmLifecycle.State.ERROR);
        check(model.busy()); check(!model.beginCompatibilityProbe());
        check(!model.beginStorageMutation());
        check(model.stopped(current,"unknown status eventually stopped"));
        check(model.beginCompatibilityProbe());
        VmLifecycle recreated=new VmLifecycle();
        try {
            check(VmLifecycle.compatibilityProbeActive());
            check(!recreated.beginCompatibilityProbe());
            check(!recreated.beginStart());
            check(!recreated.beginStorageMutation());
        } finally {
            VmLifecycle.endCompatibilityProbe();
        }
        check(recreated.beginStorageMutation());
        check(!recreated.beginCompatibilityProbe());
        recreated.endStorageMutation();
        check(recreated.beginStart());
        check(recreated.cancelUnattachedStart());
        check(recreated.state() == VmLifecycle.State.STOPPING);
        check(!recreated.beginStart());
        check(recreated.stopped(null, "Launch cancelled"));
        check(recreated.beginStart());
        recreated.attach(current);
        check(!recreated.cancelUnattachedStart());
        recreated.failStart("run/stop threw; status unavailable");
        check(recreated.busy());
        check(!recreated.beginStart()); check(!recreated.beginStorageMutation());
        recreated.reconcile(null,"STOPPED",true); check(recreated.busy());
        recreated.reconcile(old,"STOPPED",true); check(recreated.owns(current));
        check(recreated.stopped(current,"confirmed after stop failure"));
        check(recreated.beginStorageMutation()); recreated.endStorageMutation();

        // Service ownership survives Activity recreation and transient status errors.
        VmLifecycle.retainRuntimeOwner(current);
        try {
            VmLifecycle afterRecreation=new VmLifecycle();
            check(afterRecreation.busy());
            check(!afterRecreation.beginStart());
            check(!afterRecreation.beginStorageMutation());
            check(!afterRecreation.beginCompatibilityProbe());
            afterRecreation.attach(current);
            check(afterRecreation.failed(current,"getStatus threw"));
            afterRecreation.reconcile(current,"STOPPED",true);
            check(afterRecreation.busy()); // service awaits callback reason/grace
            check(afterRecreation.stopped(current,"STOP_REASON_REBOOT"));
            VmLifecycle.releaseRuntimeOwner(old); // stale release cannot unlock
            check(afterRecreation.busy());
            VmLifecycle.releaseRuntimeOwner(current);
            check(!afterRecreation.busy());
            check(afterRecreation.beginStart());
        } finally { VmLifecycle.releaseRuntimeOwner(current); }
        System.out.println("VM_LIFECYCLE_TEST=PASS");
    }
}
