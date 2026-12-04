// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.diagnostics.DiagnosticRun;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Pure identifier helpers. IDs contain hardware grouping, never an account ID. */
final class CompatibilityReportSchema {
    static final int VERSION = 3;
    private static final java.util.Set<String> LEGACY_STAGES = java.util.Set.of(
            "host", "create", "boot", "vsock", "memory", "storage", "share", "network", "gpu");
    private static final java.util.Set<String> DIAGNOSTIC_STAGES = java.util.Arrays.stream(DiagnosticRun.Stage.values())
            .map(stage -> stage.name().toLowerCase(java.util.Locale.ROOT))
            .collect(java.util.stream.Collectors.toSet());

    static boolean supportsStage(String name) {
        return LEGACY_STAGES.contains(name) || DIAGNOSTIC_STAGES.contains(name);
    }
    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss_SSS", java.util.Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String deviceId(String manufacturer, String model, String configuration) {
        // Hash disambiguates truncated slugs and separator ambiguities.
        // OTA, RAM and CPU configurations belong in each test, not in model identity.
        String identity = manufacturer + "\n" + model;
        return (manufacturer + "-" + model).substring(0, Math.min(80, manufacturer.length() + model.length() + 1))
                + "-" + sha256(identity).substring(0, 16);
    }

    static String testId(Instant timestamp) {
        return UTC.format(timestamp) + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private CompatibilityReportSchema() {}
}
