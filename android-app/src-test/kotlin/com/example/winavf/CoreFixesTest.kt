package com.example.winavf

import com.example.winavf.diagnostics.DiagnosticReportBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CoreFixesTest {

    @Suppress("unused")
    private class MockAvfSubject {
        fun setMemoryBytes(bytes: Long) {}
    }

    @Test
    fun windowsSmpDynamicGicMappingsSupport1_6_7_8_9_10_12Cpus() {
        // 1 CPU is not SMP (requires >= 2)
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(1, longArrayOf(0L), longArrayOf(0x3ffd0000L)))

        // 6, 7 (Pixel 11 Pro XL), 8 (Tab S11), 9, 10 (Exynos 2400), 12 CPUs
        for (cpus in intArrayOf(6, 7, 8, 9, 10, 12)) {
            val aff = LongArray(cpus) { it.toLong() }
            val addr = LongArray(cpus) { 0x3fff0000L - (cpus - it) * 0x20000L }
            assertTrue("Expected valid GIC mapping for $cpus CPUs",
                WindowsKdSmpBootstrap.validateGicMappings(cpus, aff, addr))
        }

        // Reject duplicate affinity, wrong stride, misaligned base, or > 16 CPUs
        val addr7 = LongArray(7) { 0x3fff0000L - (7 - it) * 0x20000L }
        val aff7 = LongArray(7) { it.toLong() }
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(7, LongArray(7) { 0L }, addr7))
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(7, aff7, addr7.clone().also { it[0] = 0x3ff10010L }))
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(7, aff7, addr7.clone().also { it[1] = it[0] + 0x10000L }))
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(17, LongArray(17) { it.toLong() },
            LongArray(17) { 0x3fff0000L - (17 - it) * 0x20000L }))
    }

    @Test
    fun sanitizePrintableAsciiExtractsUefiLinesFromBinaryKdSerial() {
        val mixed = byteArrayOf(
            0x30, 0x30, 0x30, 0x30, 0x02, 0x00, 0x00, 0x00, 0x0a,
        ) + "UEFI firmware (version 2026)\r\nAVF_BDS_START_IMAGE status=Success\r\n".toByteArray() +
            byteArrayOf(0x00, 0x01, 0xff.toByte(), 0x7f, 0x0a) +
            "!!".toByteArray() + byteArrayOf(0x0a) +
            "BOOTAA64.EFI loaded OK\n".toByteArray()

        val cleaned = CompatibilityUpload.sanitizePrintableAscii(mixed)
        assertTrue(cleaned.contains("UEFI firmware (version 2026)"))
        assertTrue(cleaned.contains("AVF_BDS_START_IMAGE status=Success"))
        assertTrue(cleaned.contains("BOOTAA64.EFI loaded OK"))
        assertFalse(cleaned.contains("\u0000"))
        assertFalse(cleaned.contains("!!"))
    }

    @Test
    fun realConsoleLogDiscoveryReadsUbuntuAndWindowsFiles() {
        val extDir = Files.createTempDirectory("openavf-ext-").toFile()
        val intDir = Files.createTempDirectory("openavf-int-").toFile()
        try {
            // Ubuntu: real files are ubuntu-persistent-serial.log + ubuntu-vm-launch-diagnostics.txt
            File(extDir, "ubuntu-persistent-serial.log").writeText("Linux version 6.8.0-arm64\nGDM started\n")
            File(extDir, "ubuntu-vm-launch-diagnostics.txt").writeText("elapsedRealtimeMs=1234 stage=display_failed\n")
            val ubuTail = MainActivity.readLatestGuestConsoleTailFromDirs(extDir, intDir, false)
            assertTrue(ubuTail.contains("ubuntu-persistent-serial.log"))
            assertTrue(ubuTail.contains("GDM started"))
            assertTrue(ubuTail.contains("stage=display_failed"))

            // Windows: real file is filesDir/windows-setup-runtime/serial.bin
            val winRuntime = File(intDir, "windows-setup-runtime").apply { mkdirs() }
            File(winRuntime, "serial.bin").writeBytes(
                "SECOND_STAGE_EDK2\r\nUEFI firmware\r\nAVF_BDS_START_IMAGE status=Success\r\n".toByteArray()
            )
            val winTail = MainActivity.readLatestGuestConsoleTailFromDirs(extDir, intDir, true)
            assertTrue(winTail.contains("UART_EVIDENCE:"))
            assertTrue(winTail.contains("wrapperMarker=true"))
            assertTrue(winTail.contains("AVF_BDS_START_IMAGE status=Success"))
        } finally {
            extDir.deleteRecursively()
            intDir.deleteRecursively()
        }
    }

    @Test
    fun hiddenApiBlockedClassifiedSeparatelyFromSignatureMismatch() {
        val device = DiagnosticReportBuilder.DeviceInfo(
            "SM-X936B", "samsung", "Mediatek MT6991", "Mali-G925", 37, 12
        )
        val hidden = DiagnosticReportBuilder.buildRuntimeReport(
            "2027-01-01_22-00-00_000_abcdef012345",
            "1.3.0", 200, "ubuntu", "llvmpipe", 8, 4096, "BOOT",
            "HIDDEN_API_BLOCKED: VirtualMachineCustomImageConfig blocked by Android hidden_api_policy",
            "", "console tail here", "", "crosvm tail here", "display tail here",
            setOf("Start requested"), device,
        )
        assertEquals("avf_init", hidden.stage())
        assertEquals("HIDDEN_API_BLOCKED", hidden.errorCode())
        assertTrue(hidden.logTail().contains("console tail here"))
        assertTrue(hidden.logTail().contains("crosvm tail here"))
        assertTrue(hidden.logTail().contains("display tail here"))

        val sig = DiagnosticReportBuilder.classifyRuntimeFailure(
            "ubuntu", "llvmpipe", 8, "BOOT",
            "SIGNATURE_MISMATCH: VirtualMachineConfig.setMemoryBytes(int)",
            "", "", "", setOf(),
        )
        assertEquals("avf_init", sig.stage())
        assertEquals("AVF_API_INCOMPATIBLE", sig.errorCode())
    }

    @Test
    fun avfCapabilitiesDistinguishesSignatureMismatchAndMissingMethod() {
        assertTrue(AvfCapabilities.Kind.values().contains(AvfCapabilities.Kind.HIDDEN_API_BLOCKED))
        assertTrue(AvfCapabilities.Kind.values().contains(AvfCapabilities.Kind.SIGNATURE_MISMATCH))

        // Overload exists with Long, requesting Int -> genuine SIGNATURE_MISMATCH
        var mismatchKind: AvfCapabilities.Kind? = null
        try {
            AvfCapabilities.method(MockAvfSubject::class.java, "setMemoryBytes", Int::class.javaPrimitiveType)
        } catch (err: AvfCapabilities.Failure) {
            mismatchKind = err.kind
        }
        assertEquals(AvfCapabilities.Kind.SIGNATURE_MISMATCH, mismatchKind)

        // Truly absent method on non-AVF class -> NoSuchMethodException (mapped to MISSING_METHOD)
        var absent = false
        try {
            AvfCapabilities.method(MockAvfSubject::class.java, "nonExistentMethod")
        } catch (_: NoSuchMethodException) {
            absent = true
        }
        assertTrue(absent)
    }

    @Test
    fun windowsSmpBspPmuAndGuestRamBounds_issue8Regression() {
        // Issue #8 (Xiaomi 24129RT7CC / MT6899): non-MT6991 CPUs must never fail BSP PMU validation.
        // PMCR_EL0.N lives in bits [15:11].
        fun pmcrWithCounters(n: Int): Long = (n.toLong() and 31L) shl 11

        // 0 counters (hypervisor hides PMU) -> safe fallback, never abort
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.SKIP_FALLBACK,
            WindowsKdSmpBootstrap.evaluateBspPmu(0L, pmcrWithCounters(0)))
        // 6 or 20 counters (e.g. Cortex-A725 on MT6899, Tensor, Exynos) -> pass without cap
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.PASS_NO_CAP,
            WindowsKdSmpBootstrap.evaluateBspPmu(0L, pmcrWithCounters(6)))
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.PASS_NO_CAP,
            WindowsKdSmpBootstrap.evaluateBspPmu(0L, pmcrWithCounters(20)))
        // Upper 32 bits non-zero in x<cpu> while w<cpu> == 0 -> still BSP (0)
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.PASS_NO_CAP,
            WindowsKdSmpBootstrap.evaluateBspPmu(0xFFFF_0000_0000_0000UL.toLong(), pmcrWithCounters(6)))
        // >20 counters (e.g. 31 on Cortex-X925) -> cap to 20
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.CAP_TO_20,
            WindowsKdSmpBootstrap.evaluateBspPmu(0L, pmcrWithCounters(31)))
        // Non-BSP CPU -> skip fallback
        assertEquals(WindowsKdSmpBootstrap.PmuDecision.SKIP_FALLBACK,
            WindowsKdSmpBootstrap.evaluateBspPmu(1L, pmcrWithCounters(31)))

        // Guest RAM bounds must cover 6 GiB / 8 GiB VMs (e.g. 16 GiB RAM phones like Xiaomi 24129RT7CC)
        assertTrue(WindowsKdSmpBootstrap.isValidGuestRamAddress(0x80000000L, 0xfffL))
        assertTrue(WindowsKdSmpBootstrap.isValidGuestRamAddress(0x1C0000000L, 3L))     // inside 6 GiB VM
        assertTrue(WindowsKdSmpBootstrap.isValidGuestRamAddress(0x27FFF0000L, 0xfffL)) // inside 8 GiB VM
        assertFalse(WindowsKdSmpBootstrap.isValidGuestRamAddress(0x7FFFF000L, 0xfffL)) // below guest RAM
        assertFalse(WindowsKdSmpBootstrap.isValidGuestRamAddress(0x1C0000001L, 3L))    // unaligned
    }
}
