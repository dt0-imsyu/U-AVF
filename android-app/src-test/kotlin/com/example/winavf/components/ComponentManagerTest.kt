package com.example.winavf.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ComponentManagerTest {

    private fun createZip(dest: File, files: Map<String, ByteArray>): String {
        ZipOutputStream(FileOutputStream(dest)).use { zos ->
            for ((name, data) in files) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(dest.readBytes())
        return HexFormat.of().formatHex(md.digest())
    }

    @Test
    fun manifestParsingAndVersionComparison() {
        val raw = """
        {
          "schemaVersion": 1,
          "channel": "components-staging",
          "generatedAt": "2027-01-01T20:00:00Z",
          "components": [
            {
              "id": "diagnostics-pack",
              "name": "Diagnostics Probe",
              "nameRu": "Диагностический зонд",
              "version": "1.2.6",
              "bundledVersion": "1.2.5",
              "archiveBytes": 1000,
              "unpackedBytes": 2000,
              "url": "https://example.invalid/diag.zip",
              "sha256": "${"a".repeat(64)}",
              "minAppVersion": "1.3.0"
            },
            {
              "id": "windows-driver-pack",
              "name": "Windows Drivers",
              "nameRu": "Драйверы Windows",
              "version": "31.0.179.6",
              "archiveBytes": 500,
              "unpackedBytes": 900,
              "url": "https://example.invalid/drv.zip",
              "sha256": "${"b".repeat(64)}",
              "minAppVersion": "1.3.0",
              "versions": [
                {
                  "version": "31.0.179.6",
                  "archiveBytes": 500,
                  "unpackedBytes": 900,
                  "url": "https://example.invalid/drv-6.zip",
                  "sha256": "${"b".repeat(64)}"
                },
                {
                  "version": "31.0.179.5",
                  "archiveBytes": 480,
                  "unpackedBytes": 860,
                  "url": "https://example.invalid/drv-5.zip",
                  "sha256": "${"c".repeat(64)}"
                }
              ]
            }
          ]
        }
        """.trimIndent()

        val manifest = ComponentCatalog.parseManifest(raw)
        assertEquals(1, manifest.schemaVersion())
        assertEquals("components-staging", manifest.channel())
        assertEquals(2, manifest.components().size)
        assertEquals("Диагностический зонд", manifest.components()["diagnostics-pack"]!!.localizedName("ru"))
        assertEquals("Diagnostics Probe", manifest.components()["diagnostics-pack"]!!.localizedName("en"))
        val drvSpec = manifest.components()["windows-driver-pack"]!!
        assertEquals(2, drvSpec.releases().size)
        assertEquals("31.0.179.6", drvSpec.releases()[0].version())
        assertEquals("31.0.179.5", drvSpec.releases()[1].version())
        assertEquals("https://example.invalid/drv-5.zip", drvSpec.releaseFor("31.0.179.5").url())

        assertTrue(ComponentCatalog.compareVersions("31.0.179.10", "31.0.179.6") > 0)
        assertTrue(ComponentCatalog.compareVersions("1.3.0", "1.2.5") > 0)
        assertEquals(0, ComponentCatalog.compareVersions("v1.3.0-remote/200", "1.3.0"))
    }

    @Test
    fun sha256MismatchDoesNotCorruptExistingComponent() {
        val root = Files.createTempDirectory("comp-sha-").toFile()
        try {
            val storage = ComponentStorage(root) { 10L shl 30 }
            val v1Zip = File(root, "v1.zip")
            val v1Sha = createZip(v1Zip, mapOf("windows-setup/BOOT.CMD" to "v1-payload".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_RUNTIME, "1.3.0", v1Zip, v1Sha, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            assertEquals("1.3.0", storage.readInstalled(ComponentCatalog.ID_WINDOWS_RUNTIME)!!.version())

            // Now attempt an update with a corrupted archive / wrong SHA-256
            val badZip = File(root, "bad.zip")
            createZip(badZip, mapOf("windows-setup/BOOT.CMD" to "corrupt-payload".toByteArray()))
            try {
                storage.verifyAndInstallArchive(
                    ComponentCatalog.ID_WINDOWS_RUNTIME, "1.3.1", badZip, "0".repeat(64), 1024L, "remote",
                    AtomicBoolean(false), null,
                )
                fail("Expected VerificationException")
            } catch (_: ComponentStorage.VerificationException) {
                // expected
            }

            // Existing v1.3.0 installation must remain intact!
            assertEquals("1.3.0", storage.readInstalled(ComponentCatalog.ID_WINDOWS_RUNTIME)!!.version())
            val resolved = storage.resolveInstalledAsset("windows-setup/BOOT.CMD")
            assertNotNull(resolved)
            assertEquals("v1-payload", resolved!!.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun multiVersionRetentionInstantSwitchAndPerVersionDeletion() {
        val root = Files.createTempDirectory("comp-rb-").toFile()
        try {
            val storage = ComponentStorage(root) { 10L shl 30 }
            val v1Zip = File(root, "drv1.zip")
            val v1Sha = createZip(v1Zip, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.6".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6", v1Zip, v1Sha, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            assertFalse(storage.hasPrevious(ComponentCatalog.ID_WINDOWS_DRIVERS))

            val v2Zip = File(root, "drv2.zip")
            val v2Sha = createZip(v2Zip, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.7".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.7", v2Zip, v2Sha, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            val v3Zip = File(root, "drv3.zip")
            val v3Sha = createZip(v3Zip, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.8".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.8", v3Zip, v3Sha, 1024L, "remote",
                AtomicBoolean(false), null,
            )

            // All 3 versions stay saved locally, newest-first!
            val saved = storage.listInstalledVersions(ComponentCatalog.ID_WINDOWS_DRIVERS)
            assertEquals(listOf("31.0.179.8", "31.0.179.7", "31.0.179.6"), saved.map { it.meta().version() })
            assertEquals("31.0.179.8", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())
            assertEquals("31.0.179.8", storage.resolveInstalledAsset("windows-drivers/uavfgpu.inf")!!.readText())

            // Instant 0ms switch to oldest saved version 31.0.179.6
            assertNotNull(storage.activateVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6"))
            assertEquals("31.0.179.6", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())
            assertEquals("31.0.179.6", storage.resolveInstalledAsset("windows-drivers/uavfgpu.inf")!!.readText())

            // Delete middle version 31.0.179.7 to reclaim space — 31.0.179.6 remains active & 31.0.179.8 stays cached
            assertTrue(storage.removeVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.7", false))
            assertEquals(
                listOf("31.0.179.8", "31.0.179.6"),
                storage.listInstalledVersions(ComponentCatalog.ID_WINDOWS_DRIVERS).map { it.meta().version() },
            )
            assertEquals("31.0.179.6", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())

            // Delete active version 31.0.179.6 -> auto-falls back to remaining newest (31.0.179.8)
            assertTrue(storage.removeVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6", false))
            assertEquals("31.0.179.8", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())
            assertEquals("31.0.179.8", storage.resolveInstalledAsset("windows-drivers/uavfgpu.inf")!!.readText())

            // Remove completely
            storage.remove(ComponentCatalog.ID_WINDOWS_DRIVERS)
            assertNull(storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS))
            assertTrue(storage.listInstalledVersions(ComponentCatalog.ID_WINDOWS_DRIVERS).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun insufficientSpaceAndCancellationAndZipSlipRejected() {
        val root = Files.createTempDirectory("comp-guards-").toFile()
        try {
            // 1. Low disk space guard
            val lowSpace = ComponentStorage(root) { 10L shl 20 } // only 10 MiB free
            try {
                lowSpace.requireSpace(50L shl 20, 100L shl 20)
                fail("Expected InsufficientSpaceException")
            } catch (err: ComponentStorage.InsufficientSpaceException) {
                assertTrue(err.requiredBytes > err.availableBytes)
            }

            // 2. Cancellation guard cleans staging
            val storage = ComponentStorage(root) { 10L shl 30 }
            val zip = File(root, "ok.zip")
            val sha = createZip(zip, mapOf(
                "component-meta.json" to """{"id":"windows-runtime-pack","version":"1.3.0"}""".toByteArray(),
                "windows-setup/OFFLINE.XML" to "<xml/>".toByteArray(),
            ))
            val peeked = ComponentStorage.peekArchiveMeta(zip)
            assertNotNull(peeked)
            assertEquals("windows-runtime-pack", peeked!!.id())
            assertEquals("1.3.0", peeked.version())

            val cancelled = AtomicBoolean(true)
            try {
                storage.verifyAndInstallArchive(
                    ComponentCatalog.ID_WINDOWS_RUNTIME, "1.3.0", zip, sha, 1024L, "remote", cancelled, null,
                )
                fail("Expected CancelledException")
            } catch (_: ComponentStorage.CancelledException) {
                // expected
            }
            assertNull(storage.readInstalled(ComponentCatalog.ID_WINDOWS_RUNTIME))

            // 3. Zip-Slip path traversal rejected (entry name normalized to null or rejected)
            assertNull(ComponentStorage.normalizeEntryName("../../etc/passwd"))
            assertNull(ComponentStorage.normalizeEntryName("../escape.txt"))
            assertEquals("windows-setup/BASE.CMD", ComponentStorage.normalizeEntryName("./windows-setup/BASE.CMD"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun dedupAssemblerReconstructsBitExactImagesAndVerifiesSha256() {
        val root = Files.createTempDirectory("comp-dedup-").toFile()
        try {
            val secA = ByteArray(512) { i -> (i * 7 + 3).toByte() }
            val secB = ByteArray(512) { i -> (i * 13 + 11).toByte() }
            val secZero = ByteArray(512)
            val secC = ByteArray(512) { i -> (255 - (i % 256)).toByte() }

            // Build two synthetic 2 KiB images sharing secA, secB, and zero sectors
            val img1 = ByteArrayOutputStream().apply {
                write(secA); write(secB); write(secZero); write(secZero)
            }.toByteArray()
            val img2 = ByteArrayOutputStream().apply {
                write(secA); write(secC); write(secZero); write(secB)
            }.toByteArray()

            val pool = ByteArrayOutputStream().apply {
                write(secA) // idx 1
                write(secB) // idx 2
                write(secC) // idx 3
            }.toByteArray()

            fun idxBytes(vararg runs: Pair<Int, Int>): ByteArray {
                val baos = ByteArrayOutputStream()
                DataOutputStream(baos).use { dos ->
                    for ((start, len) in runs) {
                        dos.writeInt(start)
                        dos.writeInt(len)
                    }
                }
                return baos.toByteArray()
            }

            fun sha256(bytes: ByteArray): String =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

            val img1Sha = sha256(img1)
            val img2Sha = sha256(img2)
            val manifestJson = """
            {
              "format": "uavf-sector-dedup-v1",
              "sectorBytes": 512,
              "poolFile": "dedup/pool.bin",
              "images": [
                {"name": "mode-a.img", "indexFile": "dedup/mode-a.img.idx", "sizeBytes": ${img1.size}, "sha256": "$img1Sha"},
                {"name": "mode-b.img", "indexFile": "dedup/mode-b.img.idx", "sizeBytes": ${img2.size}, "sha256": "$img2Sha"}
              ]
            }
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)

            val packZip = File(root, "ubuntu-dedup.zip")
            val packSha = createZip(packZip, mapOf(
                "dedup/manifest.json" to manifestJson,
                "dedup/pool.bin" to pool,
                "dedup/mode-a.img.idx" to idxBytes(1 to 2, 0 to 2),
                "dedup/mode-b.img.idx" to idxBytes(1 to 1, 3 to 1, 0 to 1, 2 to 1),
                "u-boot-wrapper-v24.Image" to "uboot".toByteArray(),
            ))

            val storage = ComponentStorage(root) { 10L shl 30 }
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_UBUNTU_RUNTIME, "1.3.0", packZip, packSha, 8192L, "remote",
                AtomicBoolean(false), null,
            )

            val out1 = storage.resolveInstalledAsset("mode-a.img")
            val out2 = storage.resolveInstalledAsset("mode-b.img")
            assertNotNull(out1)
            assertNotNull(out2)
            assertArrayEquals(img1, out1!!.readBytes())
            assertArrayEquals(img2, out2!!.readBytes())
            assertEquals(img1Sha, sha256(out1.readBytes()))
            assertEquals(img2Sha, sha256(out2.readBytes()))
            // Temporary dedup/ directory must be cleaned up automatically
            assertFalse(File(storage.activeDir(ComponentCatalog.ID_UBUNTU_RUNTIME), "dedup").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    /** Minimal pure-Java HTTP/1.1 test server on `ServerSocket` supporting Range/206 & mid-stream cuts. */
    private class MiniHttpServer(
        private val handler: (path: String, rangeHeader: String, socket: Socket) -> Unit,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        @Volatile private var running = true
        val port: Int get() = server.localPort

        init {
            pool.execute {
                while (running) {
                    val sock = try { server.accept() } catch (_: Exception) { break }
                    pool.execute {
                        try {
                            sock.use { s ->
                                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII))
                                val reqLine = reader.readLine() ?: return@use
                                val path = reqLine.split(' ').getOrNull(1).orEmpty()
                                var range = ""
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Range:", ignoreCase = true)) {
                                        range = line.substringAfter(':').trim()
                                    }
                                }
                                handler(path, range, s)
                            }
                        } catch (_: Exception) {}
                    }
                }
            }
        }

        override fun close() {
            running = false
            try { server.close() } catch (_: Exception) {}
            pool.shutdownNow()
        }
    }

    private fun writeHttpResponse(
        sock: Socket,
        status: String,
        body: ByteArray,
        offset: Int = 0,
        length: Int = body.size - offset,
        declaredLength: Int = length,
        extraHeaders: String = "",
    ) {
        val out = sock.getOutputStream()
        val hdr = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Length: ").append(declaredLength).append("\r\n")
            append("Connection: close\r\n")
            if (extraHeaders.isNotEmpty()) append(extraHeaders)
            append("\r\n")
        }
        out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        out.write(body, offset, length)
        out.flush()
    }

    @Test
    fun downloadQueueProcessesMultipleComponentsSequentially() {
        val root = Files.createTempDirectory("comp-queue-").toFile()
        val ubuZip = File(root, "ubu.zip")
        val ubuSha = createZip(ubuZip, mapOf("u-boot-wrapper-v24.Image" to ByteArray(64 * 1024) { 42 }))
        val ubuBytes = ubuZip.readBytes()

        val drvZip = File(root, "drv.zip")
        val drvSha = createZip(drvZip, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.6".toByteArray()))
        val drvBytes = drvZip.readBytes()

        val allowFirstToFinish = CountDownLatch(1)
        val firstStarted = CountDownLatch(1)
        lateinit var manifestBytes: ByteArray

        MiniHttpServer { path, _, sock ->
            when (path) {
                "/components.json" -> writeHttpResponse(sock, "200 OK", manifestBytes)
                "/ubu.zip" -> {
                    firstStarted.countDown()
                    allowFirstToFinish.await(5, TimeUnit.SECONDS)
                    writeHttpResponse(sock, "200 OK", ubuBytes)
                }
                "/drv.zip" -> writeHttpResponse(sock, "200 OK", drvBytes)
                else -> writeHttpResponse(sock, "404 Not Found", ByteArray(0))
            }
        }.use { server ->
            try {
                val baseUrl = "http://127.0.0.1:${server.port}/"
                manifestBytes = """
                {
                  "schemaVersion": 1,
                  "channel": "test",
                  "components": [
                    {
                      "id": "ubuntu-runtime-pack", "name": "Ubuntu Runtime", "version": "1.3.0",
                      "archiveBytes": ${ubuBytes.size}, "unpackedBytes": 131072,
                      "url": "${baseUrl}ubu.zip", "sha256": "$ubuSha", "minAppVersion": "1.3.0"
                    },
                    {
                      "id": "windows-driver-pack", "name": "Windows Drivers", "version": "31.0.179.6",
                      "archiveBytes": ${drvBytes.size}, "unpackedBytes": 4096,
                      "url": "${baseUrl}drv.zip", "sha256": "$drvSha", "minAppVersion": "1.3.0"
                    }
                  ]
                }
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)

                val storage = ComponentStorage(File(root, "store")) { 10L shl 30 }
                val manager = ComponentManager(storage, "${baseUrl}components.json", baseUrl) { false }

                val doneBoth = CountDownLatch(2)
                manager.downloadAndInstall(ComponentCatalog.ID_UBUNTU_RUNTIME, { doneBoth.countDown() }, { fail(it) })
                assertTrue("First download did not start", firstStarted.await(5, TimeUnit.SECONDS))

                // Enqueue second component while first is actively downloading
                manager.downloadAndInstall(ComponentCatalog.ID_WINDOWS_DRIVERS, { doneBoth.countDown() }, { fail(it) })
                assertTrue(manager.isQueued(ComponentCatalog.ID_WINDOWS_DRIVERS))
                assertEquals(ComponentManager.InstallState.QUEUED, manager.entryFor(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.state())

                // Release first download -> both must complete sequentially!
                allowFirstToFinish.countDown()
                assertTrue("Both queued downloads should finish", doneBoth.await(10, TimeUnit.SECONDS))

                assertEquals("1.3.0", storage.readInstalled(ComponentCatalog.ID_UBUNTU_RUNTIME)!!.version())
                assertEquals("31.0.179.6", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())
                assertEquals(0, manager.queuedCount())
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun interruptedDownloadPreservesPartAndResumesWithHttp206Range() {
        val root = Files.createTempDirectory("comp-resume-").toFile()
        val payload = ByteArray(180 * 1024) { i -> ((i * 31 + 17) xor (i ushr 7)).toByte() }
        val ubuZip = File(root, "ubu-resume.zip")
        val ubuSha = createZip(ubuZip, mapOf("u-boot-wrapper-v24.Image" to payload))
        val ubuBytes = ubuZip.readBytes()
        val cutAt = (ubuBytes.size * 40) / 100

        val attempts = AtomicInteger(0)
        val seenRangeHeader = AtomicReference<String>("")
        lateinit var manifestBytes: ByteArray

        MiniHttpServer { path, range, sock ->
            when (path) {
                "/components.json" -> writeHttpResponse(sock, "200 OK", manifestBytes)
                "/ubu-resume.zip" -> {
                    if (attempts.incrementAndGet() == 1) {
                        // Simulate mid-download TCP disconnect after 40%
                        writeHttpResponse(sock, "200 OK", ubuBytes, offset = 0, length = cutAt, declaredLength = ubuBytes.size)
                    } else {
                        seenRangeHeader.set(range)
                        val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                        val rem = ubuBytes.size - start
                        writeHttpResponse(
                            sock, "206 Partial Content", ubuBytes,
                            offset = start, length = rem, declaredLength = rem,
                            extraHeaders = "Content-Range: bytes $start-${ubuBytes.size - 1}/${ubuBytes.size}\r\n",
                        )
                    }
                }
                else -> writeHttpResponse(sock, "404 Not Found", ByteArray(0))
            }
        }.use { server ->
            try {
                val baseUrl = "http://127.0.0.1:${server.port}/"
                manifestBytes = """
                {
                  "schemaVersion": 1,
                  "channel": "test",
                  "components": [
                    {
                      "id": "ubuntu-runtime-pack", "name": "Ubuntu Runtime", "version": "1.3.0",
                      "archiveBytes": ${ubuBytes.size}, "unpackedBytes": ${payload.size + 4096},
                      "url": "${baseUrl}ubu-resume.zip", "sha256": "$ubuSha", "minAppVersion": "1.3.0"
                    }
                  ]
                }
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)

                val storage = ComponentStorage(File(root, "store")) { 10L shl 30 }
                val manager = ComponentManager(storage, "${baseUrl}components.json", baseUrl) { false }

                // Attempt 1: interrupted at 40% -> must fail AND preserve `.part` + `.meta.json`
                val errLatch = CountDownLatch(1)
                manager.downloadAndInstall(ComponentCatalog.ID_UBUNTU_RUNTIME, { fail("Should have dropped at 40%") }, { errLatch.countDown() })
                assertTrue("Expected interruption callback", errLatch.await(10, TimeUnit.SECONDS))

                val partial = storage.readPartialDownload(ComponentCatalog.ID_UBUNTU_RUNTIME)
                assertNotNull("Partial download must be preserved after network drop", partial)
                assertEquals(cutAt.toLong(), partial!!.downloadedBytes())
                assertTrue("Saved percent should reflect ~38%", partial.percent() in 30..45)

                // Attempt 2: resume must send Range: bytes=<cutAt>- and finish with HTTP 206!
                val okLatch = CountDownLatch(1)
                manager.downloadAndInstall(ComponentCatalog.ID_UBUNTU_RUNTIME, { okLatch.countDown() }, { fail("Resume failed: $it") })
                assertTrue("Expected resume completion", okLatch.await(10, TimeUnit.SECONDS))

                assertEquals("bytes=$cutAt-", seenRangeHeader.get())
                assertEquals("1.3.0", storage.readInstalled(ComponentCatalog.ID_UBUNTU_RUNTIME)!!.version())
                assertNull("Staging must be cleaned after install", storage.readPartialDownload(ComponentCatalog.ID_UBUNTU_RUNTIME))
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun baseComponentsAndSoleDriverVersionAreProtectedFromDeletion() {
        val root = Files.createTempDirectory("comp-protect-").toFile()
        try {
            val storage = ComponentStorage(File(root, "store")) { 10L shl 30 }
            val manager = ComponentManager(storage, "http://127.0.0.1:1/c.json", "http://127.0.0.1:1/") { id ->
                id == ComponentCatalog.ID_DIAGNOSTICS || id == ComponentCatalog.ID_WINDOWS_RUNTIME
            }

            // 1. Built-in components cannot be removed
            assertFalse(manager.entryFor(ComponentCatalog.ID_DIAGNOSTICS)!!.canRemove())
            assertFalse(manager.entryFor(ComponentCatalog.ID_WINDOWS_RUNTIME)!!.canRemove())
            assertFalse(manager.remove(ComponentCatalog.ID_DIAGNOSTICS))
            assertFalse(manager.remove(ComponentCatalog.ID_WINDOWS_RUNTIME))

            // 2. Install sole Windows driver version -> cannot be deleted!
            val drv1 = File(root, "drv1.zip")
            val sha1 = createZip(drv1, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.6".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6", drv1, sha1, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            val drvEntry1 = manager.entryFor(ComponentCatalog.ID_WINDOWS_DRIVERS)!!
            assertFalse(drvEntry1.canRemove())
            assertFalse(drvEntry1.versions().first { it.version() == "31.0.179.6" }.canDelete())
            assertFalse(manager.remove(ComponentCatalog.ID_WINDOWS_DRIVERS))
            assertFalse(manager.deleteVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6"))
            assertNotNull(storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS))

            // 3. Install a 2nd driver version -> now old version CAN be deleted, then remaining sole version is protected again!
            val drv2 = File(root, "drv2.zip")
            val sha2 = createZip(drv2, mapOf("windows-drivers/uavfgpu.inf" to "31.0.179.7".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.7", drv2, sha2, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            val drvEntry2 = manager.entryFor(ComponentCatalog.ID_WINDOWS_DRIVERS)!!
            assertTrue(drvEntry2.versions().first { it.version() == "31.0.179.6" }.canDelete())
            assertTrue(manager.deleteVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.6"))
            assertFalse(manager.deleteVersion(ComponentCatalog.ID_WINDOWS_DRIVERS, "31.0.179.7"))
            assertEquals("31.0.179.7", storage.readInstalled(ComponentCatalog.ID_WINDOWS_DRIVERS)!!.version())

            // 4. Optional Ubuntu Runtime CAN be removed completely
            val ubu = File(root, "ubu.zip")
            val ubuSha = createZip(ubu, mapOf("u-boot-wrapper-v24.Image" to "uboot".toByteArray()))
            storage.verifyAndInstallArchive(
                ComponentCatalog.ID_UBUNTU_RUNTIME, "1.3.0", ubu, ubuSha, 1024L, "remote",
                AtomicBoolean(false), null,
            )
            assertTrue(manager.entryFor(ComponentCatalog.ID_UBUNTU_RUNTIME)!!.canRemove())
            assertTrue(manager.remove(ComponentCatalog.ID_UBUNTU_RUNTIME))
            assertNull(storage.readInstalled(ComponentCatalog.ID_UBUNTU_RUNTIME))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun httpsDowngradeBlankSha256AndZipBombLimitsAreRejected_p18() {
        // 1. HTTPS -> HTTP redirect downgrade must be blocked; HTTPS -> HTTPS allowed
        val httpsOrigin = java.net.URL("https://github.com/dt0-imsyu/U-AVF/releases/download/v1/pack.zip")
        val okRedirect = ComponentManager.resolveRedirectUrl(
            httpsOrigin, "https://objects.githubusercontent.com/pack.zip"
        )
        assertEquals("https", okRedirect.protocol)

        try {
            ComponentManager.resolveRedirectUrl(httpsOrigin, "http://insecure.example/pack.zip")
            fail("Expected IOException on https -> http redirect downgrade")
        } catch (err: java.io.IOException) {
            assertTrue(err.message!!.contains("downgrade", ignoreCase = true))
        }

        try {
            ComponentManager.resolveRedirectUrl(httpsOrigin, "file:///etc/passwd")
            fail("Expected IOException on non-HTTP(S) redirect scheme")
        } catch (_: java.io.IOException) {
            // expected
        }

        val root = Files.createTempDirectory("comp-sec-").toFile()
        try {
            val storage = ComponentStorage(File(root, "store")) { 10L shl 30 }

            // 2. Blank SHA-256 must be rejected for remote installs
            val validZip = File(root, "valid.zip")
            createZip(validZip, mapOf("a.txt" to "hello".toByteArray()))
            try {
                storage.verifyAndInstallArchive(
                    ComponentCatalog.ID_UBUNTU_RUNTIME, "1.3.0", validZip, "", 1024L, "remote",
                    AtomicBoolean(false), null,
                )
                fail("Expected VerificationException when remote expectedSha256 is blank")
            } catch (_: ComponentStorage.VerificationException) {
                // expected
            }

            // 3. Zip entry-count limit
            val manyFilesZip = File(root, "many.zip")
            createZip(manyFilesZip, mapOf(
                "f1.txt" to "1".toByteArray(),
                "f2.txt" to "2".toByteArray(),
                "f3.txt" to "3".toByteArray(),
                "f4.txt" to "4".toByteArray(),
            ))
            val out1 = File(root, "out1").apply { mkdirs() }
            try {
                ComponentStorage.extractArchive(manyFilesZip, out1, AtomicBoolean(false), 3, 1024L * 1024L)
                fail("Expected IOException when archive exceeds maxFiles")
            } catch (err: java.io.IOException) {
                assertTrue(err.message!!.contains("entry count", ignoreCase = true))
            }

            // 4. Zip unpacked-bytes limit (zip bomb protection)
            val bigPayloadZip = File(root, "big.zip")
            createZip(bigPayloadZip, mapOf("payload.bin" to ByteArray(4096) { 0x41 }))
            val out2 = File(root, "out2").apply { mkdirs() }
            try {
                ComponentStorage.extractArchive(bigPayloadZip, out2, AtomicBoolean(false), 100, 1024L)
                fail("Expected IOException when archive exceeds maxUnpackedBytes")
            } catch (err: java.io.IOException) {
                assertTrue(err.message!!.contains("unpacked size", ignoreCase = true))
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
