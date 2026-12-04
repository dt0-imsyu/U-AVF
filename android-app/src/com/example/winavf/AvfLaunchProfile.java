// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import com.example.winavf.diagnostics.DeviceCompatibilityProfile;

/** Resource configuration observed in a successful disposable AVF guest run. */
record AvfLaunchProfile(long memoryBytes, String topology) {
    static final String ONE_CPU = "CPU_TOPOLOGY_ONE_CPU";
    static final String MATCH_HOST = "CPU_TOPOLOGY_MATCH_HOST";
    private static final String STORE = "avf_launch_profile";
    private static final String WINDOWS_STORE = "avf_windows_launch_profile";

    static void save(Context context, DeviceCompatibilityProfile profile) {
        if (profile.recommendedMemoryBytes() <= 0 || !ONE_CPU.equals(profile.recommendedTopology())) return;
        storage(context).edit().putString("identity", identity(context))
                .putLong("memory", profile.recommendedMemoryBytes())
                .putString("topology", profile.recommendedTopology()).apply();
    }

    static AvfLaunchProfile current(Context context) {
        var prefs = storage(context);
        if (!identity(context).equals(prefs.getString("identity", ""))) return null;
        long memory = prefs.getLong("memory", 0);
        String topology = prefs.getString("topology", "");
        return memory > 0 && ONE_CPU.equals(topology) ? new AvfLaunchProfile(memory, topology) : null;
    }

    static AvfLaunchProfile windows(Context context, String firmware, AvfLaunchProfile required) {
        var prefs = context.getSharedPreferences(WINDOWS_STORE, Context.MODE_PRIVATE);
        if (!windowsIdentity(context, firmware).equals(prefs.getString("identity", ""))) return required;
        var tested = new AvfLaunchProfile(prefs.getLong("memory", 0), prefs.getString("topology", ""));
        // A desktop observation can qualify more RAM, within the app's bounded range.
        // The required CPU topology still comes from the boot image contract.
        return tested.topology().equals(required.topology()) && tested.memoryBytes() >= required.memoryBytes()
                && tested.memoryBytes() <= 8L << 30 ? tested : required;
    }

    static void saveWindows(Context context, String firmware, AvfLaunchProfile profile) {
        if (!firmware.matches("[0-9A-F]{64}") || profile.memoryBytes() <= 0) return;
        var prefs = context.getSharedPreferences(WINDOWS_STORE, Context.MODE_PRIVATE);
        String identity = windowsIdentity(context, firmware);
        if (identity.equals(prefs.getString("identity", ""))
                && profile.memoryBytes() == prefs.getLong("memory", 0)
                && profile.topology().equals(prefs.getString("topology", ""))) return;
        prefs.edit().putString("identity", identity).putLong("memory", profile.memoryBytes())
                .putString("topology", profile.topology()).apply();
    }

    private static String windowsIdentity(Context context, String firmware) {
        return DeviceCompatibilityProfile.hash(identity(context) + "\n" + firmware + "\n"
                + Runtime.getRuntime().availableProcessors());
    }

    private static SharedPreferences storage(Context context) {
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    private static String identity(Context context) {
        String avf = "unreported";
        try {
            var apex = context.getPackageManager().getPackageInfo("com.android.virt",
                    PackageManager.PackageInfoFlags.of(PackageManager.MATCH_APEX));
            avf = Long.toString(apex.getLongVersionCode());
        } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
            // Vendors may hide their AVF module identity from the app.
        }
        return DeviceCompatibilityProfile.hash(CompatibilityAudit.SCHEMA + "\n" + Build.VERSION.SDK_INT + "\n"
                + Build.FINGERPRINT + "\n" + avf + "\n" + CompatibilityAudit.runtimeIdentity());
    }
}
