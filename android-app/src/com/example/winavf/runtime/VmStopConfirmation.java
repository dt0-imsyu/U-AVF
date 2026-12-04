// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Copyright (c) 2026 U-AVF project owner (GitHub: dt0-imsyu).
// See LICENSE-UAVF.txt and LICENSE_SCOPE.md; earlier/third-party rights preserved.
package com.example.winavf.runtime;

/** Status is fallback evidence, not a substitute for AVF's reboot/shutdown reason.
 * The grace interval delays delivery only; elapsed time never proves a VM stopped.
 * Once fallback is delivered, its cause remains unknown: a callback arriving after
 * the grace cannot revise that result or trigger a reboot for a subsequent owner. */
public final class VmStopConfirmation {
    public static final long CALLBACK_GRACE_MS=2500;
    private Object owner;
    private boolean armed, delivered;
    private long stoppedSince=-1;

    public synchronized void attach(Object vm) {
        if (owner==vm && !delivered) return; // Recreated UI preserves pending confirmation.
        if (owner!=null && !delivered) throw new IllegalStateException("VM owner retained");
        owner=vm; armed=false; delivered=false; stoppedSince=-1;
    }
    public synchronized void arm(Object vm) { if (owner==vm) armed=true; }
    /** Missing observations break consecutive stopped evidence, but never ownership. */
    public synchronized void observationFailure(Object vm) {
        if (owner==vm && !delivered) stoppedSince=-1;
    }
    public synchronized boolean stopped(Object vm) {
        if (owner!=vm || delivered) return false;
        delivered=true;
        return true;
    }
    public synchronized String status(Object vm,String status,long now) {
        if (owner!=vm || delivered || !armed) return null;
        if (!"STOPPED".equals(status) && !"DELETED".equals(status)) {
            stoppedSince=-1;
            return null;
        }
        if (stoppedSince<0) stoppedSince=now;
        if (now-stoppedSince<CALLBACK_GRACE_MS) return null;
        // This confirms exit, not whether it was shutdown, reboot, or a failure.
        return "AVF_STATUS_"+status+"_WITHOUT_CALLBACK";
    }
}
