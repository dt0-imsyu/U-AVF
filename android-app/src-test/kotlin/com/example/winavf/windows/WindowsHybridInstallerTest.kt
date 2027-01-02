package com.example.winavf

import com.example.winavf.windows.AdaptiveDisplayPresets
import com.example.winavf.windows.WindowsDriverManifest
import com.example.winavf.windows.WindowsDriverSyncImage
import com.example.winavf.windows.WindowsInstallerProgress
import com.example.winavf.windows.WindowsIsoMetadata
import com.example.winavf.windows.WindowsUnattendGenerator
import com.example.winavf.windows.WindowsWorkspaceConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class WindowsHybridInstallerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildFakeWim(xmlText: String): ByteArray {
        val xmlBytes = xmlText.toByteArray(StandardCharsets.UTF_16LE)
        val xmlOffset = 256L
        val total = (xmlOffset + xmlBytes.size).toInt()
        val buf = ByteArray(total)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("MSWIM\u0000\u0000\u0000".toByteArray(StandardCharsets.US_ASCII))
        bb.putInt(208) // cbSize
        bb.putInt(0x00010D00) // dwVersion
        // rhXmlData at offset 72: 8 bytes (size in lower 56 bits), 8 bytes offset, 8 bytes original size
        bb.position(72)
        bb.putLong(xmlBytes.size.toLong())
        bb.putLong(xmlOffset)
        bb.putLong(xmlBytes.size.toLong())
        System.arraycopy(xmlBytes, 0, buf, xmlOffset.toInt(), xmlBytes.size)
        return buf
    }

    @Test
    fun parseWimMetadata_26h2SingleAndMultiLanguage() {
        val xml = """
            <WIM>
              <IMAGE INDEX="1">
                <NAME>Windows 11 Home</NAME>
                <DISPLAYNAME>Windows 11 Home</DISPLAYNAME>
                <WINDOWS>
                  <ARCH>12</ARCH>
                  <EDITIONID>Core</EDITIONID>
                  <VERSION><MAJOR>10</MAJOR><MINOR>0</MINOR><BUILD>26300</BUILD><SPBUILD>9457</SPBUILD></VERSION>
                  <LANGUAGES><LANGUAGE>en-US</LANGUAGE><DEFAULT>en-US</DEFAULT></LANGUAGES>
                </WINDOWS>
              </IMAGE>
              <IMAGE INDEX="3">
                <NAME>Windows 11 Pro</NAME>
                <DISPLAYNAME>Windows 11 Pro</DISPLAYNAME>
                <WINDOWS>
                  <ARCH>12</ARCH>
                  <EDITIONID>Professional</EDITIONID>
                  <VERSION><MAJOR>10</MAJOR><MINOR>0</MINOR><BUILD>26300</BUILD><SPBUILD>9457</SPBUILD></VERSION>
                  <LANGUAGES><LANGUAGE>en-US</LANGUAGE><LANGUAGE>ru-RU</LANGUAGE><LANGUAGE>de-DE</LANGUAGE><DEFAULT>en-US</DEFAULT></LANGUAGES>
                </WINDOWS>
              </IMAGE>
            </WIM>
        """.trimIndent()
        val wim = buildFakeWim(xml)
        val meta = WindowsIsoMetadata.parseWimOrEsd(
            { off, dst, dstOff, len ->
                val n = minOf(len, wim.size - off.toInt())
                if (n <= 0) 0 else {
                    System.arraycopy(wim, off.toInt(), dst, dstOff, n)
                    n
                }
            },
            wim.size.toLong(),
            false,
        )
        assertFalse(meta.esd())
        assertEquals(2, meta.editions().size)
        assertEquals(1, meta.editions()[0].index())
        assertEquals("Windows 11 Home", meta.editions()[0].label())
        assertEquals(listOf("en-US"), meta.editions()[0].languages())
        assertEquals(3, meta.editions()[1].index())
        assertEquals("Windows 11 Pro", meta.editions()[1].label())
        assertEquals(listOf("en-US", "ru-RU", "de-DE"), meta.editions()[1].languages())
        assertTrue(meta.allLanguages().containsAll(listOf("en-US", "ru-RU", "de-DE")))
    }

    @Test
    fun adaptiveDisplayPresets_respectsAspectRatioAndRefresh() {
        // Tab S11: 2560x1600 120Hz (16:10)
        val tab = AdaptiveDisplayPresets.compute(2560, 1600, 120f)
        assertEquals("16:10", tab.aspectLabel())
        assertTrue(tab.refreshRates().contains(120))
        assertEquals(120, tab.defaultRefreshHz())
        assertTrue(tab.presets().any { it.width() == 2560 && it.height() == 1600 })
        assertTrue(tab.presets().any { it.width() == 1920 && it.height() == 1200 })
        assertTrue(tab.presets().any { it.width() == 1920 && it.height() == 1080 })

        // Standard 16:9 60Hz
        val fhd = AdaptiveDisplayPresets.compute(1920, 1080, 60f)
        assertEquals("16:9", fhd.aspectLabel())
        assertFalse(fhd.refreshRates().contains(120))
        assertEquals(60, fhd.defaultRefreshHz())

        // Phone 20:9 120Hz (2400x1080)
        val phone = AdaptiveDisplayPresets.compute(2400, 1080, 120f)
        assertEquals("20:9", phone.aspectLabel())
        assertTrue(phone.refreshRates().contains(120))
        assertTrue(phone.presets().all { it.width() % 8 == 0 && it.height() % 8 == 0 })
        assertTrue(phone.presets().any { it.width() == 1920 && it.height() == 1080 })

        // Tablet 4:3 60Hz (2048x1536)
        val fourThree = AdaptiveDisplayPresets.compute(2048, 1536, 60f)
        assertEquals("4:3", fourThree.aspectLabel())
        assertTrue(fourThree.presets().any { it.width() == 2048 && it.height() == 1536 })

        // Dynamic RAM presets
        assertEquals(listOf(4, 6, 8), AdaptiveDisplayPresets.safeRamPresetsGib(12L shl 30))
        assertEquals(listOf(4, 5, 6), AdaptiveDisplayPresets.safeRamPresetsGib(8L shl 30))
        assertEquals(listOf(3, 4), AdaptiveDisplayPresets.safeRamPresetsGib(6L shl 30))
    }

    @Test
    fun unattendAndInstallCmd_dynamicIndexSparseDiskAndDriverSync() {
        val cfg = WindowsWorkspaceConfig.Config(
            "Win11 Test",
            "Windows11_Client_arm64_en-us_26300_9457.iso",
            3,
            "Windows 11 Pro",
            "ru-RU",
            "31.0.179.6",
            "",
            emptyMap(),
            1920,
            1200,
            120,
            32,
            false,
            6,
            false,
            true,
            0,
            0,
            0,
            "",
            0L,
            true,
            false,
            true,
            true,
            "",
            true,
        )
        val xml = WindowsUnattendGenerator.generateOfflineUnattendXml(cfg)
        assertTrue(xml.contains("<UILanguage>ru-RU</UILanguage>"))
        assertTrue(xml.contains("<HorizontalResolution>1920</HorizontalResolution>"))
        assertTrue(xml.contains("<VerticalResolution>1200</VerticalResolution>"))
        assertTrue(xml.contains("<RefreshRate>120</RefreshRate>"))
        assertTrue(xml.contains("<Name>OpenAVF</Name>"))
        assertTrue(xml.contains("openavf-driver-sync.ps1"))
        assertFalse(xml.contains("SkipMachineOOBE"))

        val cmd = WindowsUnattendGenerator.generateInstallCmd(cfg)
        assertTrue("INSTALL.CMD must fit in 16 KiB FAT limit", cmd.toByteArray(StandardCharsets.UTF_8).size <= 16384)
        assertTrue(cmd.contains("/Index:3"))
        assertTrue(cmd.contains("create partition primary offset=8929280"))
        assertFalse("Must not hardcode 65000 MB partition size", cmd.contains("size=65000"))
        assertTrue(cmd.contains("@@OPENAVF:STAGE=DISM"))
        assertTrue(cmd.contains("SetupComplete.cmd"))
        assertTrue(cmd.contains("OpenAVF\\openavf-driver-sync"))
        assertTrue("INSTALL.CMD must allow app-approved resume when INPROG.TAG exists",
            cmd.contains("del /f /q S:\\UAVF\\INPROG.TAG"))
        assertFalse(cmd.contains("%editionSafe%"))

        val ps1 = WindowsUnattendGenerator.generateDriverSyncScript()
        assertTrue(ps1.contains("UAVFSYNC"))
        assertTrue(ps1.contains("drivers-state.json"))
        assertTrue(ps1.contains("pnputil.exe"))
        assertTrue(ps1.contains("ACPI\\UAV0001*"))
        assertTrue(ps1.contains("SYNC-REPORT.JSON"))
        assertTrue(ps1.contains("Add-PartitionAccessPath"))
        assertTrue(ps1.contains("missingFiles"))
        assertTrue(ps1.contains("extend"))
    }

    @Test
    fun driverManifest_strictInfAuditDistinguishesManifestOnlyVsComplete() {
        val sampleInf = """
            [Version]
            Signature="${'$'}Windows NT${'$'}"
            CatalogFile=uavfgpu.cat
            [SourceDisksFiles]
            uavfgpu.sys = 1,,
            uavfgpu_umd.dll = 1,,
            dxvk_d3d11.dll = 1,,
        """.trimIndent()
        val req = WindowsDriverManifest.parseInfRequiredFiles(sampleInf)
        assertEquals(listOf("uavfgpu.sys", "uavfgpu_umd.dll", "dxvk_d3d11.dll", "uavfgpu.cat"), req)

        // 1. manifest_only: INF exists, 0 binaries present
        val dirManifestOnly = tmp.newFolder("drv-manifest-only")
        File(dirManifestOnly, "uavfgpu.inf").writeText(sampleInf)
        File(dirManifestOnly, "submit-handoff.md").writeText("ignored junk")
        val mOnly = WindowsDriverManifest.buildFromDriverDirectory("31.0.179.6", dirManifestOnly)
        assertEquals(WindowsDriverManifest.MANIFEST_ONLY, mOnly.completeness())
        assertFalse(mOnly.isComplete())
        assertEquals(4, mOnly.missingFiles().size)

        // 2. complete: all required binaries + cat present -> immediately recognized as complete
        val dirComplete = tmp.newFolder("drv-complete")
        File(dirComplete, "uavfgpu.inf").writeText(sampleInf)
        req.forEach { fname -> File(dirComplete, fname).writeBytes(ByteArray(64) { 0x11 }) }
        val mComplete = WindowsDriverManifest.buildFromDriverDirectory("31.0.179.6", dirComplete)
        assertEquals(WindowsDriverManifest.COMPLETE, mComplete.completeness())
        assertTrue(mComplete.isComplete())
        assertTrue(mComplete.missingFiles().isEmpty())
        assertTrue(mComplete.hasCompiledSys())

        // 3. Config device toggles & oneCpu roundtrip
        val cfg = WindowsWorkspaceConfig.Config.defaults()
            .withDevices(false, true, true, false)
            .withOneCpu(true)
        val parsed = WindowsWorkspaceConfig.fromJson(WindowsWorkspaceConfig.toJson(cfg))
        assertFalse(parsed.audioEnabled())
        assertTrue(parsed.networkEnabled())
        assertTrue(parsed.mouseCaptureEnabled())
        assertFalse(parsed.captureHotkeysEnabled())
        assertTrue(parsed.oneCpu())
    }

    @Test
    fun sparseDiskCreateExpandAndResetToFresh_verified() {
        val disk = File(tmp.root, "win-sparse.raw").toPath()
        WindowsSetupLayout.createFresh(disk, 32)
        val expected32 = WindowsSetupLayout.totalBytesForDiskGib(32)
        assertEquals(expected32, disk.toFile().length())
        assertEquals(WindowsSetupLayout.State.FRESH, WindowsSetupLayout.read(disk))
        assertEquals(32, WindowsSetupLayout.diskGibForTotalBytes(disk.toFile().length()))

        // Expand 32 GiB -> 48 GiB and verify GPT headers/CRCs still pass
        WindowsSetupLayout.expandDisk(disk, 48)
        val expected48 = WindowsSetupLayout.totalBytesForDiskGib(48)
        assertEquals(expected48, disk.toFile().length())
        assertEquals(WindowsSetupLayout.State.FRESH, WindowsSetupLayout.read(disk))
        assertEquals(48, WindowsSetupLayout.diskGibForTotalBytes(disk.toFile().length()))

        // Resetting a FRESH disk is a safe no-op and preserves disk size & Partition 1
        WindowsSetupLayout.resetToFresh(disk)
        assertEquals(expected48, disk.toFile().length())
        assertEquals(WindowsSetupLayout.State.FRESH, WindowsSetupLayout.read(disk))

        // Truncate-before-delete reclaims file blocks immediately even if an FD is held open
        IoUtil.truncateAndDelete(disk)
        assertFalse(disk.toFile().exists())
    }

    @Test
    fun driverSyncManifestDiffAndFat32ImageRoundtrip() {
        val drvDir = tmp.newFolder("drv-31.0.179.6")
        File(drvDir, "uavfgpu.inf").writeText("[Version]\r\nDriverVer=12/07/2026,31.0.179.6\r\n")
        File(drvDir, "vulkan_malibridge.dll").writeBytes(ByteArray(128) { 0x42 })
        File(drvDir, "dxvk_d3d11.dll").writeBytes(ByteArray(128) { 0x55 })

        val manifest = WindowsDriverManifest.buildFromDriverDirectory("31.0.179.6", drvDir)
        assertEquals("31.0.179.6", manifest.packVersion())
        assertTrue(manifest.modules().any { it.type() == "inf" })
        assertTrue(manifest.modules().any { it.type() == "icd" })
        assertTrue(manifest.modules().any { it.type() == "dll" })

        val cfg = WindowsWorkspaceConfig.Config.defaults()
            .withTargetDriverVersion("31.0.179.6")
            .withGpuAccel(false)
            .withDiskSize(48, true)
        val diff = WindowsDriverManifest.diff(manifest, cfg)
        assertTrue(diff.syncNeeded())
        assertTrue(diff.gpuToggleChanged())
        assertTrue(diff.diskExpandRequested())

        val syncImg = File(tmp.root, "windows-driver-sync.img")
        WindowsDriverSyncImage.build(syncImg, cfg, manifest, drvDir)
        assertTrue(syncImg.isFile && syncImg.length() > 1024 * 1024)

        Fat32Volume.open(syncImg).use { vol ->
            assertTrue(vol.exists("driver-manifest.json"))
            assertTrue(vol.exists("sync-config.json"))
            assertTrue(vol.exists("openavf-driver-sync.ps1"))
            val manifestJson = String(vol.readFile(64 * 1024L, "driver-manifest.json"), StandardCharsets.UTF_8)
            assertTrue(manifestJson.contains("31.0.179.6"))
            val syncCfgJson = String(vol.readFile(64 * 1024L, "sync-config.json"), StandardCharsets.UTF_8)
            assertTrue(syncCfgJson.contains("\"gpuAccelEnabled\": false") || syncCfgJson.contains("\"gpuAccelEnabled\":false"))
            assertTrue(syncCfgJson.contains("\"pendingDiskExpand\": true") || syncCfgJson.contains("\"pendingDiskExpand\":true"))
        }

        // Apply guest sync report and verify pending flags clear
        val report = """{"packVersion":"31.0.179.6","gpuAccelEnabled":false,"diskExpanded":true,"displayWidth":1920,"displayHeight":1200,"displayRefreshHz":120,"modules":{"gpu-wddm":"31.0.179.6"}}"""
        val after = WindowsDriverManifest.applyGuestReport(cfg, report)
        assertEquals("31.0.179.6", after.appliedDriverVersion())
        assertFalse(after.appliedGpuAccelEnabled())
        assertFalse(after.pendingDiskExpand())
        assertFalse(after.needsDriverSync())
    }

    @Test
    fun installerProgressParser_readsRealDismPercentAndErrors() {
        val prog = """
            @@OPENAVF:STAGE=INIT:PCT=2:DETAIL=WinPE started
            @@OPENAVF:STAGE=PARTITION:PCT=6:DETAIL=Creating MSR and NTFS partition
            @@OPENAVF:STAGE=DISM:PCT=10:DETAIL=Applying Windows image (Index 3)
        """.trimIndent()
        val cons = "[OpenAVF] Running DISM...\r\n[=== 12.0% ]\r[========= 48.5% ]\r"
        val snap = WindowsInstallerProgress.parse(prog, cons, 22)
        assertEquals("DISM", snap.stageKey())
        assertEquals(48.5f, snap.dismPercent(), 0.05f)
        assertTrue("DISM 48.5% should map to ~56%, got ${snap.overallPercent()}", snap.overallPercent() in 52..60)
        assertTrue(snap.errorMessage().isEmpty())
        assertTrue(snap.consoleLines().isNotEmpty())
        assertNotNull(snap.detail())
    }
}
