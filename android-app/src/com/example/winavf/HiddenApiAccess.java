// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * Unlocks Android hidden-API reflection for AVF framework classes in-process
 * via LSPosed HiddenApiBypass, with a fallback check for
 * `settings put global hidden_api_policy 1`.
 */
public final class HiddenApiAccess {
    private static final String TAG = "OpenAVF-HiddenApi";
    private static final String[] AVF_EXEMPTION_PREFIXES = {
            "Landroid/system/virtualmachine/",
            "Landroid/system/virtualizationservice/",
            "Landroid/content/pm/IPackageManager",
            "Landroid/os/UserHandle",
            "Landroid/app/ActivityThread",
            "Landroid/os/ServiceManager",
    };

    private static volatile boolean initialized;
    private static volatile boolean bypassApplied;
    private static volatile String lastError = "";

    private HiddenApiAccess() {}

    /**
     * Exempts AVF / VirtualizationService classes from hidden-API enforcement
     * inside this process. Safe to invoke multiple times and in JVM unit tests.
     */
    public static synchronized boolean exemptAvfApis() {
        if (initialized) return bypassApplied;
        initialized = true;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            bypassApplied = true;
            return true;
        }
        try {
            boolean ok = HiddenApiBypass.addHiddenApiExemptions(AVF_EXEMPTION_PREFIXES);
            bypassApplied = ok;
            if (!ok) {
                lastError = "addHiddenApiExemptions returned false";
                Log.w(TAG, lastError);
            } else {
                Log.i(TAG, "HiddenApiBypass enabled for AVF framework classes");
            }
            return ok;
        } catch (Throwable error) {
            bypassApplied = false;
            lastError = error.getClass().getSimpleName() + ": " + error.getMessage();
            Log.w(TAG, "HiddenApiBypass unavailable: " + lastError);
            return false;
        }
    }

    public static boolean isBypassApplied() {
        return bypassApplied;
    }

    public static String lastError() {
        return lastError;
    }

    /**
     * Verifies whether hidden AVF methods (`setCustomImageConfig` and `toVsRawConfig`)
     * are actually visible via standard reflection right now.
     */
    public static boolean canSeeHiddenAvfApi() {
        try {
            Class<?> custom = Class.forName("android.system.virtualmachine.VirtualMachineCustomImageConfig");
            Class<?> customBuilder = Class.forName("android.system.virtualmachine.VirtualMachineCustomImageConfig$Builder");
            Class<?> config = Class.forName("android.system.virtualmachine.VirtualMachineConfig");
            Class<?> configBuilder = Class.forName("android.system.virtualmachine.VirtualMachineConfig$Builder");
            customBuilder.getConstructor();
            configBuilder.getMethod("setCustomImageConfig", custom);
            config.getDeclaredMethod("toVsRawConfig");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true when `settings put global hidden_api_policy 1` is set on the device. */
    public static boolean isGlobalPolicyPermissive(Context context) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), "hidden_api_policy", -1) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
