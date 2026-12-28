package com.easytier.android.ui.screens.toml

import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class LocalConfigImportPipelineTest {
    private fun newBackgroundDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    @Test
    fun `isImportImageFile matches image MIME types and supported image extensions`() {
        assertTrue(isImportImageFile(mimeType = "image/png", displayName = null))
        assertTrue(isImportImageFile(mimeType = "image/jpeg", displayName = "photo"))
        assertTrue(isImportImageFile(mimeType = "IMAGE/WEBP", displayName = "qr"))
        assertTrue(isImportImageFile(mimeType = "application/octet-stream", displayName = "qr-code.png"))
        assertTrue(isImportImageFile(mimeType = "application/octet-stream", displayName = "SCAN.JPG"))
        assertTrue(isImportImageFile(mimeType = null, displayName = "share.jpeg"))
        assertTrue(isImportImageFile(mimeType = null, displayName = "export.webp"))

        assertFalse(isImportImageFile(mimeType = "application/zip", displayName = "backup.zip"))
        assertFalse(isImportImageFile(mimeType = "text/plain", displayName = "office.toml"))
        assertFalse(isImportImageFile(mimeType = "application/toml", displayName = "qr.png.toml"))
        assertFalse(isImportImageFile(mimeType = "application/octet-stream", displayName = "archive.zip"))
        assertFalse(isImportImageFile(mimeType = null, displayName = null))
    }

    @Test
    fun `IMPORT_DOCUMENT_MIME_TYPES includes image wildcard alongside zip and text`() {
        assertTrue("image/*" in IMPORT_DOCUMENT_MIME_TYPES)
        assertTrue("application/zip" in IMPORT_DOCUMENT_MIME_TYPES)
        assertTrue("text/*" in IMPORT_DOCUMENT_MIME_TYPES)
        assertTrue("*/*" in IMPORT_DOCUMENT_MIME_TYPES)
    }

    @Test
    fun `decodes valid QR image and maps QR error outcomes`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val validToml =
                """
                [network_identity]
                network_name = "qr-mesh"
                network_secret = "secret"
                """.trimIndent()

            val decoded =
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "image/png" to "qr.png" },
                    decodeQrRaw = { Result.success(validToml) },
                    openInputStream = {
                        fail("Should not open plain stream for image")
                        null
                    },
                )
            assertEquals(LocalConfigImportResult.DecodedToml(validToml), decoded)

            assertEquals(
                LocalConfigImportResult.QrNotFound,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "image/jpeg" to "photo.jpg" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { null },
                ),
            )

            assertEquals(
                LocalConfigImportResult.QrNotFound,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "image/jpeg" to "blank.jpg" },
                    decodeQrRaw = { Result.success("   ") },
                    openInputStream = { null },
                ),
            )

            assertEquals(
                LocalConfigImportResult.QrPayloadTooLarge,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { null to "big.webp" },
                    decodeQrRaw = { Result.success("oversized") },
                    decodeQrPayload = { QrDecodeOutcome.PayloadTooLarge },
                    openInputStream = { null },
                ),
            )

            assertEquals(
                LocalConfigImportResult.QrInvalidPayload,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "image/png" to "not-easytier.png" },
                    decodeQrRaw = { Result.success("https://example.com") },
                    openInputStream = { null },
                ),
            )

            assertEquals(
                LocalConfigImportResult.QrImageReadFailed,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "image/png" to "broken.png" },
                    decodeQrRaw = { Result.failure(IllegalArgumentException("bad image")) },
                    openInputStream = { null },
                ),
            )
        }

    @Test
    fun `decodes ZIP archive, rejects empty ZIP, and surfaces corrupt ZIP as ReadFailed`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val encoded =
                TomlZipCodec.encode(
                    listOf(
                        SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh")),
                        SavedNetwork(id = "id-2", config = NetworkConfig(networkName = "home-nas")),
                    ),
                )

            val zipResult =
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "application/zip" to "backup.zip" },
                    decodeQrRaw = {
                        fail("Should not invoke QR decoder for ZIP")
                        Result.success(null)
                    },
                    openInputStream = { ByteArrayInputStream(encoded.zipBytes) },
                )
            assertTrue(zipResult is LocalConfigImportResult.ZipArchive)
            val archive = zipResult as LocalConfigImportResult.ZipArchive
            assertEquals("backup.zip", archive.archiveName)
            assertEquals(2, archive.archive.entries.size)

            val emptyZipBytes =
                ByteArrayOutputStream()
                    .apply {
                        ZipOutputStream(this).use { zos ->
                            zos.putNextEntry(ZipEntry("readme.txt"))
                            zos.write("hello".toByteArray(Charsets.UTF_8))
                            zos.closeEntry()
                        }
                    }.toByteArray()
            val emptyZipResult =
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "application/zip" to "empty.zip" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(emptyZipBytes) },
                )
            assertEquals(LocalConfigImportResult.EmptyZipArchive, emptyZipResult)

            val truncatedZip = encoded.zipBytes.copyOf(encoded.zipBytes.size / 2)
            val corruptZipResult =
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "application/zip" to "corrupt.zip" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(truncatedZip) },
                )
            assertTrue(corruptZipResult is LocalConfigImportResult.ReadFailed)
        }

    @Test
    fun `decodes UTF-8 TOML with BOM and rejects empty, binary, invalid UTF-8, and oversized files`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val rawToml = "[network_identity]\nnetwork_name = \"mesh\"\n"
            val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + rawToml.toByteArray(Charsets.UTF_8)

            assertEquals(
                LocalConfigImportResult.DecodedToml(rawToml),
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "text/plain" to "mesh.toml" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(bomBytes) },
                ),
            )

            assertEquals(
                LocalConfigImportResult.EmptyFile,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "text/plain" to "empty.toml" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(ByteArray(0)) },
                ),
            )

            assertEquals(
                LocalConfigImportResult.EmptyFile,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "text/plain" to "null-stream.toml" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { null },
                ),
            )

            // Binary file with NUL bytes (e.g. PDF / ELF / arbitrary binary)
            val binaryWithNul = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x00, 0x01, 0x02)
            assertEquals(
                LocalConfigImportResult.InvalidUtf8OrBinary,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "application/octet-stream" to "doc.pdf" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(binaryWithNul) },
                ),
            )

            // Malformed UTF-8 without NUL bytes
            val malformedUtf8 = byteArrayOf(0xC3.toByte(), 0x28, 0xA0.toByte(), 0xA1.toByte())
            assertEquals(
                LocalConfigImportResult.InvalidUtf8OrBinary,
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "application/octet-stream" to "corrupt.bin" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream(malformedUtf8) },
                ),
            )

            // Oversized payload exceeds maxTomlBytes
            val oversized =
                LocalConfigImportPipeline.importSource(
                    maxTomlBytes = 16,
                    ioDispatcher = dispatcher,
                    queryMetadata = { "text/plain" to "huge.toml" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { ByteArrayInputStream("a".repeat(32).toByteArray(Charsets.UTF_8)) },
                )
            assertTrue(oversized is LocalConfigImportResult.ReadFailed)
            assertTrue(
                (oversized as LocalConfigImportResult.ReadFailed)
                    .cause
                    .message
                    ?.contains("16") == true,
            )
        }

    @Test
    fun `propagates CancellationException from stream reading`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            try {
                LocalConfigImportPipeline.importSource(
                    ioDispatcher = dispatcher,
                    queryMetadata = { "text/plain" to "cancel.toml" },
                    decodeQrRaw = { Result.success(null) },
                    openInputStream = { throw CancellationException("cancelled") },
                )
                fail("Expected CancellationException to be propagated")
            } catch (e: CancellationException) {
                assertEquals("cancelled", e.message)
            }
        }

    @Test
    fun `importSource runs on injected dispatcher and round trips UTF-8`() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val workerThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-read-worker")
            try {
                val content = "# 配置导出\n[network_identity]\nnetwork_name = \"测试网络\"\n"
                val output = ByteArrayOutputStream()

                val writeResult =
                    writeBytesToStream(
                        bytes = content.toByteArray(Charsets.UTF_8),
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) { output }
                assertTrue(writeResult.isSuccess)

                val readResult =
                    LocalConfigImportPipeline.importSource(
                        ioDispatcher = dispatcher,
                        queryMetadata = { "text/plain" to "export.toml" },
                        decodeQrRaw = { Result.success(null) },
                        openInputStream = {
                            workerThread.set(Thread.currentThread().name)
                            ByteArrayInputStream(output.toByteArray())
                        },
                    )

                assertTrue(
                    "Expected worker thread prefix 'toml-read-worker', got '${workerThread.get()}'",
                    workerThread.get()?.startsWith("toml-read-worker") == true,
                )
                assertNotEquals(callerThread, workerThread.get())
                assertEquals(LocalConfigImportResult.DecodedToml(content), readResult)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `importSource accepts exact MAX_IMPORT_TOML_BYTES limit and stops early on oversized input`() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-limit")
            try {
                val exactBytes = ByteArray(MAX_IMPORT_TOML_BYTES) { 'a'.code.toByte() }
                val exactResult =
                    LocalConfigImportPipeline.importSource(
                        ioDispatcher = dispatcher,
                        queryMetadata = { "text/plain" to "exact.toml" },
                        decodeQrRaw = { Result.success(null) },
                        openInputStream = { ByteArrayInputStream(exactBytes) },
                    )
                assertTrue(exactResult is LocalConfigImportResult.DecodedToml)
                assertEquals(
                    MAX_IMPORT_TOML_BYTES,
                    (exactResult as LocalConfigImportResult.DecodedToml).rawToml.length,
                )

                val readCalls = AtomicInteger(0)
                val oversizedStream =
                    object : InputStream() {
                        private var remaining = MAX_IMPORT_TOML_BYTES + 65_536

                        override fun read(): Int = if (remaining-- > 0) 'x'.code else -1

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int {
                            readCalls.incrementAndGet()
                            if (remaining <= 0) return -1
                            val toRead = minOf(len, remaining)
                            b.fill('x'.code.toByte(), off, off + toRead)
                            remaining -= toRead
                            return toRead
                        }
                    }

                val oversizedResult =
                    LocalConfigImportPipeline.importSource(
                        ioDispatcher = dispatcher,
                        queryMetadata = { "text/plain" to "oversized.toml" },
                        decodeQrRaw = { Result.success(null) },
                        openInputStream = { oversizedStream },
                    )
                assertTrue(oversizedResult is LocalConfigImportResult.ReadFailed)
                val cause = (oversizedResult as LocalConfigImportResult.ReadFailed).cause
                assertTrue(
                    "Expected size limit error message, got: ${cause.message}",
                    cause.message?.contains(MAX_IMPORT_TOML_BYTES.toString()) == true,
                )
                // Verify reading stopped promptly once limit was exceeded rather than draining the whole stream.
                assertTrue(readCalls.get() <= (MAX_IMPORT_TOML_BYTES / DEFAULT_BUFFER_SIZE) + 2)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `importSource cancels in-flight chunked read`() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-inflight-cancel")
            try {
                val firstChunkRead = CountDownLatch(1)
                val allowSecondChunk = CountDownLatch(1)
                val completedNormally = AtomicReference(false)

                val job =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        LocalConfigImportPipeline.importSource(
                            ioDispatcher = dispatcher,
                            queryMetadata = { "text/plain" to "chunked.toml" },
                            decodeQrRaw = { Result.success(null) },
                            openInputStream = {
                                object : InputStream() {
                                    private var chunks = 0

                                    override fun read(): Int = 'a'.code

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        chunks++
                                        if (chunks == 1) {
                                            b[off] = 'a'.code.toByte()
                                            firstChunkRead.countDown()
                                            return 1
                                        }
                                        allowSecondChunk.await(5, TimeUnit.SECONDS)
                                        b[off] = 'b'.code.toByte()
                                        return 1
                                    }
                                }
                            },
                        )
                        completedNormally.set(true)
                    }

                assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
                job.cancel()
                allowSecondChunk.countDown()
                job.join()

                assertTrue(job.isCancelled)
                assertEquals(false, completedNormally.get())
            } finally {
                dispatcher.close()
            }
        }
}
