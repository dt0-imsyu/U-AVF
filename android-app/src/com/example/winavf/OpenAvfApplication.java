// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.app.Application;
import android.content.Context;

/**
 * Application entry point that unlocks AVF hidden-API reflection as early as possible
 * before any Activity, Service, or AVF preflight touches `android.system.virtualmachine.*`.
 */
public final class OpenAvfApplication extends Application {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        HiddenApiAccess.exemptAvfApis();
    }
}
