package com.example.winavf;

import com.example.winavf.runtime.VmStopConfirmation;

public final class VmStopConfirmationTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        Object vm=new Object(), stale=new Object(), next=new Object();
        VmStopConfirmation monitor=new VmStopConfirmation();
        monitor.attach(vm);
        check(monitor.status(vm,"STOPPED",0)==null); // created, not run yet
        monitor.arm(vm);
        check(monitor.status(vm,"RUNNING",100)==null); // error is not exit
        check(monitor.status(vm,"UNKNOWN",10_000)==null);
        check(monitor.status(vm,"STOPPED",11_000)==null);
        monitor.attach(vm); // Activity recreation preserves pending grace
        check(monitor.status(vm,"STOPPED",12_000)==null);
        check(!monitor.stopped(stale));
        check(monitor.stopped(vm)); // callback reboot reason wins over polling
        check(!monitor.stopped(vm)); // callback delivered once
        check(monitor.status(vm,"STOPPED",20_000)==null);

        monitor.attach(next);
        monitor.arm(next);
        check(!monitor.stopped(vm)); // prior generation cannot terminate next VM
        check(monitor.status(next,"STOPPED",30_000)==null);
        // Exceptions break consecutive stopped observations, without releasing ownership.
        try { throw new Exception("getStatus failed"); }
        catch (Exception expected) { monitor.observationFailure(next); }
        check(monitor.status(next,"STOPPED",40_000)==null); // full grace starts again
        check(monitor.status(next,"STOPPED",42_499)==null);
        check(monitor.status(next,"UNKNOWN",42_500)==null); // resets evidence
        check(monitor.status(next,"RUNNING",50_000)==null); // failed stop retains owner
        boolean blocked=false;
        try { monitor.attach(vm); }
        catch (IllegalStateException expected) { blocked=true; }
        check(blocked);
        check(monitor.status(next,"DELETED",60_000)==null);
        monitor.observationFailure(vm); // stale failure must not reset current evidence
        String reason=monitor.status(next,"DELETED",62_500);
        check("AVF_STATUS_DELETED_WITHOUT_CALLBACK".equals(reason));
        check(!"STOP_REASON_REBOOT".equals(reason)); // fallback never guesses a reboot
        check(monitor.stopped(next));
        check(!monitor.stopped(next));
        Object successor=new Object();
        monitor.attach(successor);
        monitor.arm(successor);
        // The old callback arrives after fallback grace AND after a new owner started.
        check(!monitor.stopped(next));
        check(monitor.status(next,"STOPPED",90_000)==null);
        check(monitor.status(successor,"RUNNING",90_000)==null);
        blocked=false;
        try { monitor.attach(next); }
        catch (IllegalStateException expected) { blocked=true; }
        check(blocked); // stale callback did not deliver/release successor
        check(monitor.stopped(successor));
        System.out.println("VM_STOP_CONFIRMATION_TEST=PASS");
    }
}
