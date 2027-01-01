package com.example.winavf.diagnostics

import com.example.winavf.ShizukuAvfGranter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class DiagnosticAndShizukuTest {

    private val tabS11 = DiagnosticReportBuilder.DeviceInfo(
        "SM-X736B",
        "samsung",
        "MediaTek MT6991",
        "Mali-G925",
        36,
        12,
    )

    @Test
    fun shizukuMediaTekDetectionAndAdbFallback() {
        assertTrue(ShizukuAvfGranter.isMediaTekDevice("MediaTek", "mt6991", "gts11", "MT6991"))
        assertTrue(ShizukuAvfGranter.isMediaTekDevice("", "qcom", "dimensity9400", ""))
        assertFalse(ShizukuAvfGranter.isMediaTekDevice("Qualcomm", "qcom", "kalama", "SM8550"))

        val cmds = ShizukuAvfGranter.adbGrantCommands("com.example.winavf")
        assertTrue(cmds.contains("adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE"))
        assertTrue(cmds.contains("adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE"))

        assertEquals(ShizukuAvfGranter.Status.GRANTED, ShizukuAvfGranter.resolveStatus(true, false, false, false))
        assertEquals(ShizukuAvfGranter.Status.READY, ShizukuAvfGranter.resolveStatus(false, true, true, true))
        assertEquals(ShizukuAvfGranter.Status.NEEDS_AUTH, ShizukuAvfGranter.resolveStatus(false, true, true, false))
        assertEquals(ShizukuAvfGranter.Status.NOT_RUNNING, ShizukuAvfGranter.resolveStatus(false, false, true, false))
        assertEquals(ShizukuAvfGranter.Status.NOT_INSTALLED, ShizukuAvfGranter.resolveStatus(false, false, false, false))
    }

    @Test
    fun classifiesUbuntuWhiteScreen() {
        val cls = DiagnosticReportBuilder.classifyRuntimeFailure(
            "UBUNTU",
            "llvmpipe",
            4,
            "BOOT",
            "Display timeout: white screen after GDM started",
            "none",
            "Started gdm.service\nCAPTURE_SESSION_UNAVAILABLE",
            "",
            setOf("Virtual machine created", "Linux kernel", "GDM started"),
        )
        assertEquals("ubuntu_white_screen", cls.stage())
        assertEquals("UBUNTU_X11_CAPTURE_UNAVAILABLE", cls.errorCode())
        assertEquals("ubuntu:ubuntu_white_screen:ubuntu_x11_capture_unavailable:llvmpipe", cls.errorSignature())
    }

    @Test
    fun classifiesLmkdKillAndMavkCrash() {
        val lmkd = DiagnosticReportBuilder.classifyRuntimeFailure(
            "WINDOWS",
            "mavk",
            8,
            "RUNTIME",
            "Process killed by Android LMKD",
            "REASON_LOW_MEMORY|proc=:mavk|pss=4120MB|rss=4380MB",
            "",
            "",
            setOf("LMKD kill detected"),
        )
        assertEquals("lmkd_kill", lmkd.stage())
        assertEquals("LMKD_MAVK_KILL", lmkd.errorCode())
        assertEquals("windows:lmkd_kill:lmkd_mavk_kill", lmkd.errorSignature())

        val mavk = DiagnosticReportBuilder.classifyRuntimeFailure(
            "UBUNTU",
            "mavk",
            4,
            "BOOT",
            "Mavk display disconnected",
            "REASON_CRASH_NATIVE|proc=:mavk|status=11",
            "",
            "VK_ERROR_DEVICE_LOST",
            setOf("Desktop presented"),
        )
        assertEquals("mavk_crash", mavk.stage())
        assertEquals("MAVK_PROCESS_CRASH", mavk.errorCode())
        assertEquals("ubuntu:mavk_crash:mavk_process_crash:mavk", mavk.errorSignature())
    }

    @Test
    fun classifiesMulticoreHangAndWindowsKdCrash() {
        val mc = DiagnosticReportBuilder.classifyRuntimeFailure(
            "UBUNTU",
            "llvmpipe",
            8,
            "BOOT",
            "VM boot timeout during SMP bringup",
            "none",
            "rcu_sched self-detected stall on CPU 4",
            "",
            setOf("Virtual machine created", "UEFI started", "Linux kernel"),
        )
        assertEquals("multicore_boot", mc.stage())
        assertEquals("MULTICORE_KERNEL_STALL", mc.errorCode())
        assertEquals("ubuntu:multicore_boot:multicore_kernel_stall:vcpu8", mc.errorSignature())

        val winKd = DiagnosticReportBuilder.classifyRuntimeFailure(
            "WINDOWS",
            "mavk",
            8,
            "BOOT",
            "KD memory read failed with status 0xc0000005",
            "none",
            "WINDOWS_SMP_ONLINE=8",
            "",
            setOf("Virtual machine created", "UEFI started", "Windows kernel"),
        )
        assertEquals("windows_boot", winKd.stage())
        assertEquals("KD_STATUS_C0000005", winKd.errorCode())
        assertEquals("windows:windows_boot:kd_status_c0000005", winKd.errorSignature())
    }

    @Test
    fun classifiesAvfPermissionsAndUefiAbort() {
        val perm = DiagnosticReportBuilder.classifyRuntimeFailure(
            "UBUNTU",
            "llvmpipe",
            1,
            "BOOT",
            "SecurityException: android.permission.USE_CUSTOM_VIRTUAL_MACHINE denied",
            "none",
            "",
            "",
            emptySet(),
        )
        assertEquals("avf_permissions", perm.stage())
        assertEquals("AVF_PERMISSION_DENIED", perm.errorCode())

        val uefi = DiagnosticReportBuilder.classifyRuntimeFailure(
            "WINDOWS",
            "mavk",
            1,
            "BOOT",
            "StartImage BOOTAA64.EFI returned EFI_ABORTED",
            "none",
            "EDK II StartImage EFI_ABORTED",
            "",
            setOf("UEFI started"),
        )
        assertEquals("uefi_boot", uefi.stage())
        assertEquals("UEFI_START_IMAGE_ABORTED", uefi.errorCode())
    }

    @Test
    fun compactsAndSanitizesLogsWithinSparkLimit() {
        val hugeConsole = buildString {
            repeat(3000) { i ->
                append("line-$i /data/user/0/com.example.winavf/files/secret.img Bearer tok_1234567890abcdef user@example.com 192.168.1.42\n")
            }
            append("FINAL_TAIL_MARKER_1796\n")
        }
        val sections = linkedMapOf(
            "exit_reasons" to "REASON_LOW_MEMORY|proc=main|pss=3900MB",
            "guest_console" to hugeConsole,
        )
        val compact = DiagnosticReportBuilder.compactLogs(sections, 4096)
        assertTrue(compact.truncated())
        assertTrue(compact.utf8Bytes() <= 4096)
        assertEquals(compact.text().toByteArray(StandardCharsets.UTF_8).size, compact.utf8Bytes())
        assertTrue(compact.text().contains("FINAL_TAIL_MARKER_1796"))
        assertFalse(compact.text().contains("/data/user/0/"))
        assertFalse(compact.text().contains("tok_1234567890abcdef"))
        assertFalse(compact.text().contains("user@example.com"))
        assertFalse(compact.text().contains("192.168.1.42"))
    }

    @Test
    fun buildsFullRuntimeReportAndAvfSnapshot() {
        val report = DiagnosticReportBuilder.buildRuntimeReport(
            "2027-01-01_14-00-00_000_abcdef012345",
            "1.3.0",
            200,
            "UBUNTU",
            "llvmpipe",
            8,
            4096,
            "BOOT",
            "White screen after GDM started",
            "none",
            "Started gdm.service\nwhite screen frame blank",
            "",
            "",
            "",
            setOf("Virtual machine created", "GDM started"),
            tabS11,
        )
        assertEquals("1.3.0", report.appVersion())
        assertEquals(200, report.versionCode())
        assertEquals("ubuntu", report.guestOs())
        assertEquals("llvmpipe", report.graphicsProfile())
        assertEquals(8, report.vcpuCount())
        assertTrue(report.multicore())
        assertEquals(4096, report.vmRamMb())
        assertEquals("ubuntu_white_screen", report.stage())
        assertTrue(report.logBytes() <= DiagnosticReportBuilder.MAX_REPORT_LOG_BYTES)

        val snap = DiagnosticReportBuilder.buildAvfSnapshot(
            "2027-01-01_14-00-00_000_abcdef012346",
            "1.3.0",
            200,
            "none",
            "mavk",
            8,
            4096,
            false,
            "NEEDS_WORK",
            "cpu",
            "MULTICORE_TIMEOUT",
            tabS11,
            "360000000/16",
            "a".repeat(64),
            mapOf("avf_stages" to "cpu=TIMEOUT code=MULTICORE_TIMEOUT"),
        )
        assertEquals("multicore_boot", snap.stage())
        assertEquals("none:multicore_boot:multicore_timeout:vcpu8", snap.errorSignature())
        assertTrue(snap.logBytes() <= DiagnosticReportBuilder.MAX_SNAPSHOT_LOG_BYTES)
    }

    @Test
    fun diagnosticsChecksDropH264UseMaliBridgeAndIncludeWindows() {
        assertEquals("MaliBridge", CompatibilityChecks.LABELS[24])
        assertEquals("Windows", CompatibilityChecks.LABELS[25])
        val gfx = CompatibilityChecks.Section.GRAPHICS.checks.toList()
        assertTrue("MaliBridge must be in GRAPHICS", gfx.contains(24))
        assertTrue("llvmpipe must be in GRAPHICS", gfx.contains(29))
        assertTrue("softpipe must be in GRAPHICS", gfx.contains(31))
        assertFalse("Legacy H.264 check must not be in GRAPHICS", gfx.contains(30))
        val guest = CompatibilityChecks.Section.GUEST.checks.toList()
        assertTrue("Windows check must be in GUEST", guest.contains(25))

        val checks = Array(32) { "Not checked" }
        checks[0] = "Passed · Android 16 / ARM64"
        checks[1] = "Passed · AVF API available"
        checks[2] = "Passed · granted"
        checks[3] = "Passed · SHA-256 verified"
        checks[4] = "Passed"
        checks[5] = "Passed"
        checks[6] = "Passed"
        checks[8] = "Passed"
        checks[16] = "PASS · CPU_OK"
        checks[24] = "PASS · MALIBRIDGE_HOST_VULKAN_AHB_READY · Mali-G925"
        checks[25] = "PASS · WINDOWS_AVF_API_READY · Windows AVF binder API & SMP topology available"
        checks[26] = "Passed · Required AVF methods"
        checks[29] = "PASS · LLVMPIPE_PIXEL_READBACK"
        val rd = ReadinessSummary.fromChecks(checks, 12L shl 30, true)
        assertEquals("ready_multicore", rd.ubuntuVerdict())
        assertEquals("likely_ready", rd.windowsVerdict())
        assertEquals("malibridge_ready", rd.gpuAccelVerdict())
        assertEquals("llvmpipe_ready", rd.softRenderVerdict())
        assertTrue(rd.multicoreReady())
        assertEquals("ok", rd.memoryStatus())
    }
}
