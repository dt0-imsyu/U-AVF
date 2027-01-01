// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.components;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Unified runtime asset resolver:
 * 1) Checks downloaded/updated modular components in `<filesDir>/components/<id>/current/` FIRST.
 * 2) Falls back transparently to bundled APK `AssetManager` (so built-in `diagnostics-pack`
 *    and legacy fat APKs keep working seamlessly with zero breakage).
 */
public final class ComponentAssetStore {
    private ComponentAssetStore() {}

    public static InputStream open(Context context, String assetPath) throws IOException {
        File installed = ComponentManager.get(context).storage().resolveInstalledAsset(assetPath);
        if (installed != null && installed.isFile()) {
            return new FileInputStream(installed);
        }
        return context.getAssets().open(assetPath);
    }

    public static boolean exists(Context context, String assetPath) {
        File installed = ComponentManager.get(context).storage().resolveInstalledAsset(assetPath);
        if (installed != null && installed.isFile()) return true;
        try (InputStream in = context.getAssets().open(assetPath)) {
            return in.read() != -1;
        } catch (IOException absent) {
            return false;
        }
    }

    public static boolean existsInApkAssets(Context context, String assetPath) {
        try (InputStream in = context.getAssets().open(assetPath)) {
            return in.read() != -1;
        } catch (IOException absent) {
            return false;
        }
    }

    public static String[] list(Context context, String dirPath) throws IOException {
        Set<String> merged = new LinkedHashSet<>(
                ComponentManager.get(context).storage().listInstalledAssets(dirPath));
        try {
            String[] bundled = context.getAssets().list(dirPath);
            if (bundled != null) {
                for (String name : bundled) merged.add(name);
            }
        } catch (IOException ignored) {}
        return merged.toArray(new String[0]);
    }
}
