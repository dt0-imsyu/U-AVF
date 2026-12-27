// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Copyright (c) 2026 U-AVF project owner (GitHub: dt0-imsyu).
// See LICENSE-UAVF.txt and LICENSE_SCOPE.md; earlier/third-party rights preserved.
package com.example.winavf;

/** Only configurations representable by the shipped AVF builders. */
final class WorkspaceConfig {
    final int ramGiB, width, height;
    final boolean oneCpu;
    WorkspaceConfig(int ramGiB, boolean oneCpu, String resolution) {
        if(ramGiB < 2 || ramGiB > 7)
            throw new IllegalArgumentException("Unsupported memory choice");
        switch(resolution) {
            case "1280x800": width=1280; height=800; break;
            case "1920x1080": width=1920; height=1080; break;
            case "1920x1200": width=1920; height=1200; break;
            default: throw new IllegalArgumentException("Unsupported display size");
        }
        this.ramGiB=ramGiB; this.oneCpu=oneCpu;
    }
    static long liveMemoryBytes(int mib) {
        if (mib < 2048 || mib > 7168 || mib % 256 != 0)
            throw new IllegalArgumentException("Invalid Live memory size in MiB: " + mib);
        return ((long) mib) << 20;
    }

    long memoryBytes() { return (long)ramGiB*1073741824L; }
    String topology() { return oneCpu?"CPU_TOPOLOGY_ONE_CPU":"CPU_TOPOLOGY_MATCH_HOST"; }
    String resolution() { return width+"x"+height; }
    static boolean supportsDisplay(int width,int height) {
        return (width==1280 && height==800) || (width==800 && height==1280)
                || (width==1920 && (height==1080 || height==1200))
                || (height==1920 && (width==1080 || width==1200));
    }
}
