package com.easytier.android.ui.screens.networks

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.easytier.android.ExportDraftHolderViewModel
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.screens.toml.QrDecodeOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class NetworksDirectImportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRepository(
        testScope: TestScope,
        fileName: String,
    ): NetworksRepository {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dataStore =
            PreferenceDataStoreFactory.create(
                scope = TestScope(dispatcher + SupervisorJob()),
                produceFile = { File(tempFolder.root, "$fileName.preferences_pb") },
            )
        return NetworksRepository(
            dataStore = dataStore,
            scope = testScope.backgroundScope,
            decodeDispatcher = dispatcher,
        )
    }

    @Test
    fun `clean valid unique TOML saves directly to repository`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(this, "clean_import")
            val validToml =
                """
                [network_identity]
                network_name = "office-mesh"
                network_secret = "s3cr3t"

                [[peer]]
                uri = "tcp://public.easytier.top:11010"
                """.trimIndent()

            val outcome =
                directImportToml(
                    rawToml = validToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )

            assertTrue(outcome is DirectImportOutcome.Saved)
            val saved = (outcome as DirectImportOutcome.Saved).network
            assertEquals("office-mesh", saved.config.networkName)
            assertEquals("s3cr3t", saved.config.networkSecret)

            val stored = repo.getAll()
            assertEquals(1, stored.size)
            assertEquals(saved.id, stored.first().id)
            assertEquals("office-mesh", stored.first().config.networkName)
        }

    @Test
    fun `duplicate network name falls back to review without saving`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(this, "dup_import")
            repo.save(NetworksRepository.newNetwork(NetworkConfig(networkName = "office-mesh")))

            val duplicateToml =
                """
                [network_identity]
                network_name = "office-mesh"
                network_secret = "new-secret"
                """.trimIndent()

            val outcome =
                directImportToml(
                    rawToml = duplicateToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )

            assertTrue(outcome is DirectImportOutcome.NeedsReview)
            val review = outcome as DirectImportOutcome.NeedsReview
            assertEquals(DirectImportReviewReason.DuplicateName, review.reason)
            assertEquals(duplicateToml, review.rawToml)
            assertEquals(1, repo.getAll().size)
        }

    @Test
    fun `valid TOML with skipped-field warnings falls back to review without saving`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(this, "warn_import")
            val warningToml =
                """
                [network_identity]
                network_name = "warn-mesh"
                network_secret = "secret"

                [[proxy_network]]
                cidr = ""
                """.trimIndent()

            val outcome =
                directImportToml(
                    rawToml = warningToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )

            assertTrue(outcome is DirectImportOutcome.NeedsReview)
            val review = outcome as DirectImportOutcome.NeedsReview
            assertEquals(DirectImportReviewReason.Warnings, review.reason)
            assertEquals(warningToml, review.rawToml)
            assertTrue(repo.getAll().isEmpty())
        }

    @Test
    fun `invalid TOML syntax falls back to review without saving`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(this, "invalid_import")
            val invalidToml = "[network_identity\nnetwork_name = \"broken\""

            val outcome =
                directImportToml(
                    rawToml = invalidToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )

            assertTrue(outcome is DirectImportOutcome.NeedsReview)
            val review = outcome as DirectImportOutcome.NeedsReview
            assertEquals(DirectImportReviewReason.ParseError, review.reason)
            assertEquals(invalidToml, review.rawToml)
            assertTrue(repo.getAll().isEmpty())
        }

    @Test
    fun `blank network name normalizes to default and detects duplicate on second import`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(this, "blank_name_import")
            val blankNameToml =
                """
                [network_identity]
                network_name = "   "
                network_secret = "secret"
                """.trimIndent()

            val first =
                directImportToml(
                    rawToml = blankNameToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )
            assertTrue(first is DirectImportOutcome.Saved)
            assertEquals("default", (first as DirectImportOutcome.Saved).network.config.networkName)

            val second =
                directImportToml(
                    rawToml = blankNameToml,
                    networksRepository = repo,
                    parseDispatcher = dispatcher,
                )
            assertTrue(second is DirectImportOutcome.NeedsReview)
            assertEquals(DirectImportReviewReason.DuplicateName, (second as DirectImportOutcome.NeedsReview).reason)
            assertEquals(1, repo.getAll().size)
        }

    @Test
    fun `ExportDraftHolderViewModel consumes pending import text once and supports clearing`() {
        val holder = ExportDraftHolderViewModel()
        assertNull(holder.consumePendingImportText())
        assertNull(holder.consumePendingImportReviewReason())

        holder.setPendingImportText("ipv4 = \"10.0.0.1\"", DirectImportReviewReason.Warnings)
        assertEquals("ipv4 = \"10.0.0.1\"", holder.consumePendingImportText())
        assertEquals(DirectImportReviewReason.Warnings, holder.consumePendingImportReviewReason())
        assertNull(holder.consumePendingImportText())
        assertNull(holder.consumePendingImportReviewReason())

        holder.setPendingImportText("stale", DirectImportReviewReason.ParseError)
        holder.clearPendingImportText()
        assertNull(holder.consumePendingImportText())
        assertNull(holder.consumePendingImportReviewReason())
    }

    @Test
    fun `ExportDraftHolderViewModel consumes pending batch import once and clears mutually exclusive text`() {
        val holder = ExportDraftHolderViewModel()
        val encoded =
            TomlZipCodec.encode(
                listOf(SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh"))),
            )
        val archive = TomlZipCodec.decode(ByteArrayInputStream(encoded.zipBytes)).getOrThrow()

        assertNull(holder.consumePendingBatchImport())

        holder.setPendingImportText("stale = true")
        holder.setPendingBatchImport(archive, "backup.zip")
        assertNull(holder.consumePendingImportText())

        val consumed = holder.consumePendingBatchImport()
        assertNotNull(consumed)
        assertEquals("backup.zip", consumed?.archiveName)
        assertEquals(1, consumed?.archive?.entries?.size)
        assertNull(holder.consumePendingBatchImport())

        holder.setPendingBatchImport(archive, "backup.zip")
        holder.clearPendingBatchImport()
        assertNull(holder.consumePendingBatchImport())
    }

    @Test
    fun `classifyPickedImportFile hands off ZIP archive, rejects empty ZIP, and keeps plain TOML direct`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val encoded =
                TomlZipCodec.encode(
                    listOf(
                        SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh")),
                        SavedNetwork(id = "id-2", config = NetworkConfig(networkName = "home-nas")),
                    ),
                )

            val zipAction =
                classifyPickedImportFile(
                    mimeType = "application/zip",
                    displayName = "my-backup.zip",
                    dispatcher = dispatcher,
                ) {
                    ByteArrayInputStream(encoded.zipBytes)
                }.getOrThrow()
            assertTrue(zipAction is PickedImportFileAction.BatchZip)
            val batchZip = zipAction as PickedImportFileAction.BatchZip
            assertEquals("my-backup.zip", batchZip.archiveName)
            assertEquals(2, batchZip.archive.entries.size)

            val emptyZipBytes =
                ByteArrayOutputStream()
                    .apply {
                        ZipOutputStream(this).use { zos ->
                            zos.putNextEntry(ZipEntry("readme.txt"))
                            zos.write("not a toml".toByteArray(Charsets.UTF_8))
                            zos.closeEntry()
                        }
                    }.toByteArray()
            val emptyZipAction =
                classifyPickedImportFile(
                    mimeType = "application/zip",
                    displayName = "empty.zip",
                    dispatcher = dispatcher,
                ) {
                    ByteArrayInputStream(emptyZipBytes)
                }.getOrThrow()
            assertEquals(PickedImportFileAction.EmptyZipArchive, emptyZipAction)

            val plainToml = "[network_identity]\nnetwork_name = \"single-net\"\n"
            val tomlAction =
                classifyPickedImportFile(
                    mimeType = "text/plain",
                    displayName = "single-net.toml",
                    dispatcher = dispatcher,
                ) {
                    ByteArrayInputStream(plainToml.toByteArray(Charsets.UTF_8))
                }.getOrThrow()
            assertEquals(PickedImportFileAction.DirectToml(plainToml), tomlAction)
        }

    @Test
    fun `classifyPickedImportFile fails cleanly on corrupt ZIP without falling back to DirectToml`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val encoded =
                TomlZipCodec.encode(
                    listOf(SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh"))),
                )
            val truncatedZipBytes = encoded.zipBytes.copyOf(encoded.zipBytes.size / 2)

            val result =
                classifyPickedImportFile(
                    mimeType = "application/zip",
                    displayName = "corrupt.zip",
                    dispatcher = dispatcher,
                ) {
                    ByteArrayInputStream(truncatedZipBytes)
                }

            assertTrue(result.isFailure)
        }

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
    fun `decodePickedQrImage routes valid TOML and surfaces QR decode errors cleanly`() =
        runTest {
            val validToml =
                """
                [network_identity]
                network_name = "qr-mesh"
                network_secret = "secret"
                """.trimIndent()

            assertEquals(
                PickedQrImageOutcome.DecodedToml(validToml),
                decodePickedQrImage(decodeQrRaw = { Result.success(validToml) }),
            )
            assertEquals(
                PickedQrImageOutcome.NoQrFound,
                decodePickedQrImage(decodeQrRaw = { Result.success(null) }),
            )
            assertEquals(
                PickedQrImageOutcome.NoQrFound,
                decodePickedQrImage(decodeQrRaw = { Result.success("   ") }),
            )
            assertEquals(
                PickedQrImageOutcome.InvalidPayload,
                decodePickedQrImage(decodeQrRaw = { Result.success("https://example.com/not-a-config") }),
            )
            assertEquals(
                PickedQrImageOutcome.PayloadTooLarge,
                decodePickedQrImage(
                    decodeQrRaw = { Result.success("oversized") },
                    decodePayload = { QrDecodeOutcome.PayloadTooLarge },
                ),
            )
            assertEquals(
                PickedQrImageOutcome.ReadFailed,
                decodePickedQrImage(decodeQrRaw = { Result.failure(IllegalArgumentException("Invalid image")) }),
            )
        }
}
