package com.easytier.android.ui.screens.toml

import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class LocalConfigImportPipelineTest {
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
}
