package com.example.winavf;

import java.time.Instant;
import java.util.HashSet;

public final class CompatibilityReportSchemaTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        check(CompatibilityReportSchema.supportsStage("h264_transport"));
        check(CompatibilityReportSchema.supportsStage("softpipe"));
        check(CompatibilityReportSchema.supportsStage("share"));
        check(!CompatibilityReportSchema.supportsStage("private_log"));
        check(CompatibilityReportSchema.sha256("").equals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"));
        var when = Instant.parse("2026-11-26T12:34:56.123456Z");
        var ids = new HashSet<String>();
        for (int i = 0; i < 10000; i++) {
            String id = CompatibilityReportSchema.testId(when);
            check(id.matches("2026-11-26_12-34-56_123_[a-f0-9]{12}"));
            check(ids.add(id));
        }
        String first = CompatibilityReportSchema.deviceId("a-b", "c", "api36-ram12-cpu8");
        String second = CompatibilityReportSchema.deviceId("a", "b-c", "api36-ram12-cpu8");
        check(!first.equals(second));
        check(first.equals(CompatibilityReportSchema.deviceId("a-b", "c", "api36-ram12-cpu8")));
        check(first.equals(CompatibilityReportSchema.deviceId("a-b", "c", "api37-ram16-cpu4")));
        check(CompatibilityReportSchema.deviceId("a".repeat(48), "b".repeat(64), "api36-ram12-cpu8").length() == 97);
        System.out.println("CompatibilityReportSchemaTest PASS (10000 same-millisecond IDs)");
    }
}
