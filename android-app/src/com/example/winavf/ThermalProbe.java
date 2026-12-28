// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.HardwarePropertiesManager;
import android.os.PowerManager;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.Arrays;

/** Honest non-root thermal sensor probe for Android 17 (API 36/37). Never fabricates readings. */
final class ThermalProbe {
    private static final String TAG = "UAVF-Thermal";

    private ThermalProbe() {}

    static void runAsync(Context context) {
        final Context app = context.getApplicationContext();
        new Thread(() -> probe(app), "OpenAVF-ThermalProbe").start();
    }

    private static String readSmallFile(File f) {
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line = br.readLine();
            return line != null ? line.trim() : "<empty>";
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName() + ":" + t.getMessage();
        }
    }

    private static void probe(Context app) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== OpenAVF Non-Root Thermal Probe (SDK=")
          .append(android.os.Build.VERSION.SDK_INT).append(") ===\n");

        // 1. HardwarePropertiesManager
        try {
            HardwarePropertiesManager hpm =
                    (HardwarePropertiesManager) app.getSystemService(Context.HARDWARE_PROPERTIES_SERVICE);
            if (hpm == null) {
                sb.append("HPM: service=null\n");
            } else {
                int[] types = {
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU,
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_BATTERY,
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_SKIN
                };
                String[] names = {"CPU", "GPU", "BATTERY", "SKIN"};
                for (int i = 0; i < types.length; i++) {
                    try {
                        float[] vals = hpm.getDeviceTemperatures(
                                types[i], HardwarePropertiesManager.TEMPERATURE_CURRENT);
                        sb.append("HPM.").append(names[i]).append(": ")
                          .append(Arrays.toString(vals)).append('\n');
                    } catch (Throwable t) {
                        sb.append("HPM.").append(names[i]).append(": BLOCKED (")
                          .append(t.getClass().getSimpleName()).append(": ")
                          .append(t.getMessage()).append(")\n");
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("HPM: ERROR ").append(t).append('\n');
        }

        // 2. PowerManager thermal headroom & status
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                sb.append("PowerManager.thermalStatus=").append(pm.getCurrentThermalStatus()).append('\n');
                sb.append("PowerManager.thermalHeadroom(0)=").append(pm.getThermalHeadroom(0)).append('\n');
            }
        } catch (Throwable t) {
            sb.append("PowerManager: ERROR ").append(t).append('\n');
        }

        // 3. BatteryManager EXTRA_TEMPERATURE
        try {
            Intent bat = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int raw = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (raw != Integer.MIN_VALUE) {
                    sb.append(String.format("BatteryManager.EXTRA_TEMPERATURE=%.1f C (raw=%d)\n", raw / 10.0, raw));
                } else {
                    sb.append("BatteryManager.EXTRA_TEMPERATURE=UNAVAILABLE\n");
                }
            }
        } catch (Throwable t) {
            sb.append("BatteryManager: ERROR ").append(t).append('\n');
        }

        // 4. /sys/class/thermal/thermal_zone*
        File tzRoot = new File("/sys/class/thermal");
        String[] list = tzRoot.list();
        sb.append("sysfs /sys/class/thermal list=").append(list == null ? "null(denied)" : list.length).append('\n');
        int readable = 0;
        int denied = 0;
        for (int i = 0; i < 64; i++) {
            File z = new File("/sys/class/thermal/thermal_zone" + i);
            File tf = new File(z, "temp");
            File ty = new File(z, "type");
            if (!z.exists() && !tf.exists()) continue;
            String tVal = readSmallFile(tf);
            String typeVal = readSmallFile(ty);
            if (!tVal.startsWith("ERR:")) {
                readable++;
                if (readable <= 20) {
                    sb.append("  zone").append(i).append(" [").append(typeVal).append("]=").append(tVal).append('\n');
                }
            } else {
                denied++;
                if (denied <= 3) {
                    sb.append("  zone").append(i).append(" [").append(typeVal).append("]=").append(tVal).append('\n');
                }
            }
        }
        sb.append("sysfs summary: readable=").append(readable).append(" denied=").append(denied).append('\n');

        String report = sb.toString();
        for (String line : report.split("\n")) {
            Log.i(TAG, line);
        }
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir != null) {
                try (FileWriter fw = new FileWriter(new File(dir, "thermal-probe-report.txt"), false)) {
                    fw.write(report);
                }
            }
        } catch (Throwable ignored) {}
    }
}
