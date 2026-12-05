// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.diagnostics.DiagnosticRun.Stage;
import java.util.Locale;
import java.util.Map;

/** Safe identifiers from the actual AVF operation. Keep the original cause local. */
record AvfAttemptFailure(Stage stage, String guest, boolean createAttempted, AvfCapabilities.Failure cause) {
    Map<String, Object> fields() {
        if (!cause.owner.startsWith("android.system.virtual")) return Map.of();
        Throwable original = cause.getCause();
        return Map.of(
                "stage", stage.name().toLowerCase(Locale.ROOT), "guest", guest,
                "createAttempted", createAttempted, "reason", cause.kind.name(),
                "class", bounded(cause.owner, 128), "method", bounded(cause.member, 64),
                "signature", bounded(cause.signature, 512), "overloads", bounded(cause.overloads, 2048),
                "exception", original == null ? "" : bounded(original.getClass().getName(), 128));
    }

    private static String bounded(String value, int size) {
        return value.substring(0, Math.min(size, value.length()));
    }
}
