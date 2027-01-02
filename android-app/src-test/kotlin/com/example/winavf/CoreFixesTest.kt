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

    @Test
    fun adaptiveDisplayResolutionsAndArrivalTrackerEviction_p01_p06() {
        // P0-1: Adaptive phone/tablet/4:3/16:9/20:9 resolutions accepted
        assertTrue(WorkspaceConfig.supportsDisplay(2400, 1080))
        assertTrue(WorkspaceConfig.supportsDisplay(1920, 864))
        assertTrue(WorkspaceConfig.supportsDisplay(2048, 1536))
        assertTrue(WorkspaceConfig.supportsDisplay(1280, 720))
        assertTrue(WorkspaceConfig.supportsDisplay(1080, 2400))
        assertTrue(WorkspaceConfig.supportsDisplay(3840, 2160))
        assertTrue(WorkspaceConfig.supportsDisplay(640, 480))
        // Odd dimensions or out of bounds rejected
        assertFalse(WorkspaceConfig.supportsDisplay(1921, 1080))
        assertFalse(WorkspaceConfig.supportsDisplay(1920, 1081))
        assertFalse(WorkspaceConfig.supportsDisplay(320, 240))
        assertFalse(WorkspaceConfig.supportsDisplay(640, 400))
        assertFalse(WorkspaceConfig.supportsDisplay(4098, 2160))

        // P0-6: ArrivalTracker evicts oldest FIFO entries beyond 120 instead of crashing
        val tracker = EncodedDisplayProbe.ArrivalTracker(120, 5_000_000_000L)
        val baseNs = 1_000_000_000L
        for (i in 0 until 200) {
            tracker.record(i.toLong() * 16_666L, baseNs + i * 1_000_000L)
        }
        assertEquals(120, tracker.size())
        // Oldest PTS (0) evicted; newest PTS (199) retained
        assertEquals(null, tracker.remove(0L))
        assertTrue(tracker.remove(199L * 16_666L) != null)
    }

    @Test
    fun smpEfiCpuSyncClusteredMpidrGicv4AndLoaderBaseAbove4Gib_p03() {
        // P0-3: syncTargetCpusFromEfi adapts to real EFI CPU count when host cores are thermally offlined
        val smp = WindowsKdSmpBootstrap(null, 6)
        assertEquals(6, smp.targetCpus())
        assertEquals(8, smp.syncTargetCpusFromEfi(8L))
        assertEquals(8, smp.targetCpus())

        // Clustered MPIDR (Aff1 != 0) + GICv3 (0x20000) stride
        val clusteredAff = longArrayOf(0x000L, 0x001L, 0x100L, 0x101L, 0x200L, 0x201L)
        val gicv3Addr = LongArray(6) { 0x3ff00000L + it * 0x20000L }
        assertTrue(WindowsKdSmpBootstrap.validateGicMappings(6, clusteredAff, gicv3Addr))

        // GICv4 (0x40000) stride outside 0x30000000..0x40000000 (e.g. non-crosvm 0x080a0000)
        val gicv4Addr = LongArray(6) { 0x080a0000L + it * 0x40000L }
        assertTrue(WindowsKdSmpBootstrap.validateGicMappings(6, clusteredAff, gicv4Addr))

        // Duplicate clustered MPIDR rejected
        val dupAff = longArrayOf(0x000L, 0x100L, 0x100L, 0x101L, 0x200L, 0x201L)
        assertFalse(WindowsKdSmpBootstrap.validateGicMappings(6, dupAff, gicv4Addr))

        // loaderBase > 4 GiB accepted on 6-8+ GiB VMs
        assertTrue(WindowsKdSession.isValidLoaderBase(0x0_8000_0000L))
        assertTrue(WindowsKdSession.isValidLoaderBase(0x1_8000_0000L))
        assertTrue(WindowsKdSession.isValidLoaderBase(0x2_4000_0000L))
        assertFalse(WindowsKdSession.isValidLoaderBase(0x0_7FFF_F000L))
        assertFalse(WindowsKdSession.isValidLoaderBase(0x1_8000_0001L))
    }

    @Test
    fun compatibilityAuditVerifiesUpdatedDiagnosticsPackManifest_p13() {
        val dir = Files.createTempDirectory("diag-pack-upd-").toFile()
        try {
            val bootBytes = "updated-boot-image-v2".toByteArray()
            val wrapperBytes = "updated-wrapper-v2".toByteArray()
            File(dir, AvfCompatibilityProbe.ASSET).writeBytes(bootBytes)
            File(dir, "uavf-compat125-v1-wrapper.Image").writeBytes(wrapperBytes)
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val bootSha = java.util.HexFormat.of().withUpperCase().formatHex(md.digest(bootBytes))
            md.reset()
            val wrapSha = java.util.HexFormat.of().withUpperCase().formatHex(md.digest(wrapperBytes))
            val manifestJson = """
                {
                  "schema": 1,
                  "assets": {
                    "${AvfCompatibilityProbe.ASSET}": {"bytes": ${bootBytes.size}, "sha256": "$bootSha"},
                    "uavf-compat125-v1-wrapper.Image": {"bytes": ${wrapperBytes.size}, "sha256": "$wrapSha"}
                  }
                }
            """.trimIndent()
            File(dir, AvfCompatibilityProbe.MANIFEST).writeText(manifestJson)

            // Must pass even though hashes differ from compile-time BundledPlatformAssets!
            CompatibilityAudit.verifyManifestAsset(dir, AvfCompatibilityProbe.MANIFEST)
            CompatibilityAudit.verifyManifestAsset(dir, AvfCompatibilityProbe.ASSET)
            CompatibilityAudit.verifyManifestAsset(dir, "uavf-compat125-v1-wrapper.Image")

            // Tampering with an asset must fail verification
            File(dir, AvfCompatibilityProbe.ASSET).writeBytes("tampered-boot-image!".toByteArray())
            var failed = false
            try {
                CompatibilityAudit.verifyManifestAsset(dir, AvfCompatibilityProbe.ASSET)
            } catch (_: SecurityException) {
                failed = true
            }
            assertTrue("Expected SecurityException on tampered diagnostics asset", failed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun kernelResolverAllocatesFallbackAndSplitCavesWhenTextTailBelow320Bytes_p14() {
        val exec = 0x60000020 // CODE | EXECUTE | READ
        val discardableExec = 0x62000020 // + DISCARDABLE

        // Case 1: .text has only 64 bytes tail (< 320B), KVASCODE has 512 bytes tail -> uses KVASCODE
        val tightText = WindowsKdKernelResolver.Section(".text", 0x1000, 0x0FC0, 0x0FC0, exec)
        val kvascode = WindowsKdKernelResolver.Section("KVASCODE", 0x20000, 0x0E00, 0x0E00, exec)
        val initSec = WindowsKdKernelResolver.Section("INIT", 0x30000, 0x0800, 0x0800, discardableExec)
        val cave1 = WindowsKdKernelResolver.allocateCodeCaves(listOf(tightText, kvascode, initSec), tightText, null)
        assertTrue(cave1.cntvCave() >= kvascode.mappedEnd() && cave1.pmccCave() + 244 <= kvascode.pageAlignedEnd())

        // Case 2: .text has 96 bytes tail and PAGELK has 272 bytes tail (neither fits 320B alone) -> split caves!
        val text96 = WindowsKdKernelResolver.Section(".text", 0x1000, 0x0FA0, 0x0FA0, exec)
        val pagelk272 = WindowsKdKernelResolver.Section("PAGELK", 0x40000, 0x0EF0, 0x0EF0, exec)
        val cave2 = WindowsKdKernelResolver.allocateCodeCaves(listOf(text96, pagelk272, initSec), text96, null)
        assertTrue(cave2.cntvCave() >= text96.mappedEnd() && cave2.camCave() + 32 <= text96.pageAlignedEnd())
        assertTrue(cave2.pmccCave() >= pagelk272.mappedEnd() && cave2.pmccCave() + 244 <= pagelk272.pageAlignedEnd())

        // Case 3: Only discardable INIT has room -> must reject (never place permanent thunks in INIT)
        var threw = false
        try {
            WindowsKdKernelResolver.allocateCodeCaves(listOf(tightText, initSec), tightText, null)
        } catch (_: java.io.IOException) {
            threw = true
        }
        assertTrue("Expected IOException when only discardable INIT has room", threw)
    }

    @Test
    fun ramClampingSparseUbuntuDiskAndDriverSyncSecurity_p15_p19() {
        // P1-5: Windows RAM clamped safely for 8 GiB devices
        assertEquals(4, com.example.winavf.windows.WindowsWorkspaceConfig.safeRamGib(6, 8L shl 30))
        assertEquals(6, com.example.winavf.windows.WindowsWorkspaceConfig.safeRamGib(6, 12L shl 30))
        assertEquals(8, com.example.winavf.windows.WindowsWorkspaceConfig.safeRamGib(8, 16L shl 30))
        assertEquals(4, com.example.winavf.windows.WindowsWorkspaceConfig.safeRamGib(2, 8L shl 30))

        // P1-5: Ubuntu sparse disk creation requires ~6 GiB (prefix + ISO + 2 GiB reserve), not 38 GiB
        val sparseReq = UbuntuWorkspaceMedia.requiredSparseCreateBytes(3_967_463_424L)
        assertTrue("Expected sparse Ubuntu requirement < 8 GiB, got $sparseReq", sparseReq < (8L shl 30))
        assertTrue("Expected sparse Ubuntu requirement > 5 GiB, got $sparseReq", sparseReq > (5L shl 30))

        // P1-4: Non-stock regf hive validation & checksum update
        val hive = ByteArray(4096)
        hive[0] = 'r'.code.toByte(); hive[1] = 'e'.code.toByte()
        hive[2] = 'g'.code.toByte(); hive[3] = 'f'.code.toByte()
        assertTrue(WindowsIsoBootRuntime.isValidRegfHive(hive))
        WindowsIsoBootRuntime.fixRegfHeaderChecksum(hive)
        val storedCsum = java.nio.ByteBuffer.wrap(hive).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(508)
        assertTrue(storedCsum != 0)
        // Verdict 2 (experimental build) no longer hard-blocks
        WindowsWimPayload.requireSetupImage(2)

        // P1-9: openavf-driver-sync.ps1 validates paths and never blindly imports *.cer to Root CA
        val ps1 = com.example.winavf.windows.WindowsUnattendGenerator.generateDriverSyncScript()
        assertTrue(ps1.contains("function Resolve-SafeSubPath"))
        assertTrue(ps1.contains("trustedCerts"))
        assertFalse("Must never blindly add certificates to Windows Root CA store",
            ps1.contains("certutil.exe -addstore Root"))
    }
}
