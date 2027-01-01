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
        assertTrue(cmds.contains("adb shell settings put global hidden_api_policy 1"))
        // USE_CUSTOM_VIRTUAL_MACHINE (gids=[]) MUST be granted before MANAGE_VIRTUAL_MACHINE (gids=[3013])
        // so Android's GID-change process kill only happens after both permissions are granted.
        assertEquals("android.permission.USE_CUSTOM_VIRTUAL_MACHINE", ShizukuAvfGranter.PERMS[0])
        assertEquals("android.permission.MANAGE_VIRTUAL_MACHINE", ShizukuAvfGranter.PERMS[1])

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
        checks[24] = "PASS · GPU_4STAGE_MALI_READY · verdict=ready|fail_stage=none|s1=PASS|s2=PASS|s3=PASS|vendor=mali|gpu=Mali-G925-Immortalis MC12|vk=1.3.278|driver=0xc401000"
        checks[25] = "PASS · WINDOWS_SMP_ACPI_VERIFIED · smp=8/8|gicc=8|acpi=FADT,MADT,GTDT,SPCR,DBG2|acpi_opt_missing=PPTT,MCFG|ram_mib=3895|disk=1|vsock=1|binder=1"
        checks[26] = "Passed · Required AVF methods"
        checks[29] = "PASS · LLVMPIPE_PIXEL_READBACK"
        val rd = ReadinessSummary.fromChecks(checks, 12L shl 30, true)
        assertEquals("ready_multicore", rd.ubuntuVerdict())
        assertEquals("ready_smp_acpi", rd.windowsVerdict())
        assertEquals("malibridge_ready", rd.gpuAccelVerdict())
        assertEquals("llvmpipe_ready", rd.softRenderVerdict())
        assertEquals("mali", rd.gpuVendor())
        assertEquals("none", rd.gpuFailStage())
        assertEquals(8, rd.windowsSmpCpus())
        assertEquals("FADT,MADT,GTDT,SPCR,DBG2", rd.windowsAcpiTables())
        assertTrue(rd.multicoreReady())
        assertEquals("ok", rd.memoryStatus())
    }

    @Test
    fun parsesFourStageGpuProbeAcrossVendorsAndFailures() {
        val mali = GpuProbeReport.parse("verdict=ready|fail_stage=none|s1=PASS|s2=PASS|s3=PASS|vendor=mali|gpu=Mali-G925-Immortalis MC12|vk=1.3.278|driver=0xc401000")
        assertEquals("ready", mali.verdict())
        assertEquals("malibridge_ready", mali.firebaseVerdict())
        assertEquals("mali", mali.vendor())

        val adreno = GpuProbeReport.parse("verdict=experimental|fail_stage=none|s1=PASS|s2=PASS|s3=PASS|vendor=adreno|gpu=Adreno 750|vk=1.3.260|driver=0x100")
        assertEquals("experimental", adreno.verdict())
        assertEquals("experimental_non_mali", adreno.firebaseVerdict())
        assertEquals("adreno", adreno.vendor())

        val powervr = GpuProbeReport.parse("verdict=limited|fail_stage=stage2_optional_ext|s1=PASS|s2=WARN|s3=PASS|vendor=powervr|gpu=PowerVR DXT|vk=1.1.0|driver=0x22|missing_opt=dynamic_rendering")
        assertEquals("limited", powervr.verdict())
        assertEquals("limited", powervr.firebaseVerdict())
        assertEquals("stage2_optional_ext", powervr.failStage())

        val brokenAhb = GpuProbeReport.parse("verdict=unsupported|fail_stage=stage3_ahb_path|s1=PASS|s2=PASS|s3=FAIL|vendor=xclipse|gpu=Samsung Xclipse 940|vk=1.3.250|driver=0x9|detail=readback_mismatch")
        assertEquals("unsupported", brokenAhb.verdict())
        assertEquals("unavailable", brokenAhb.firebaseVerdict())
        assertEquals("stage3_ahb_path", brokenAhb.failStage())
    }

    @Test
    fun parsesWindowsSmpAndAcpiAuditEvidence() {
        val serial = """
            UEFI firmware (version  built at 00:00:00 on Jan  1 2024)
            ACPI_AUDIT FADT=17EBE8B18 flags=00300000 armboot=0003 sum=1
            ACPI_AUDIT MADT=17EBE8D98 len=166 sum=1 GTDT=17EBE8C98 len=104 sum=1
            ACPI_AUDIT RSDP=17EBE8018 rev=2 sum=1 extsum=1 XSDT=17EBE8F18 len=100 sum=1
            ACPI_AUDIT XSDT[0]=17EBE8B18 sig=50434146 sum=1
            ACPI_AUDIT XSDT[1]=17EBE8C98 sig=54445447 sum=1
            ACPI_AUDIT XSDT[2]=17EBE8D98 sig=43495041 sum=1
            ACPI_AUDIT XSDT[3]=17EBE8E98 sig=52435053 sum=1
            ACPI_AUDIT XSDT[6]=17EBE8898 sig=32474244 sum=1
            ACPI_AUDIT GICC[0] uid=0 mpidr=0 flags=00000001 gicr=0
            ACPI_AUDIT GICC[1] uid=1 mpidr=1 flags=00000001 gicr=0
            UAVF_COMPAT_CPU online=8
            UAVF_COMPAT_MEMORY flags=1 bytes=4084658176
            UAVF_COMPAT_DISK proof=PASS offset=133173248 bytes=32
        """.trimIndent()
        val ok = WindowsProbeEvidence.parse(serial, true, true, 8, "")
        assertTrue(ok.passed())
        assertEquals(8, ok.onlineCpus())
        assertEquals(2, ok.giccCount())
        assertTrue(ok.acpiTables().containsAll(listOf("FADT", "MADT", "GTDT", "SPCR", "DBG2")))
        assertEquals(listOf("PPTT", "MCFG"), ok.missingOptionalAcpi())

        val singleCpu = WindowsProbeEvidence.parse(serial.replace("online=8", "online=1"), true, true, 8, "")
        assertFalse(singleCpu.passed())
        assertTrue(singleCpu.passedSingleCpuOnly())
        assertEquals("WINDOWS_SMP_BOOT_FAILED", singleCpu.failureCode())
    }
}
