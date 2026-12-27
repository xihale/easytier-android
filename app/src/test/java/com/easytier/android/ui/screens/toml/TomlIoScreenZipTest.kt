package com.easytier.android.ui.screens.toml

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.resolveBatchImportedNetworks
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TomlIoScreenZipTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun sampleNetworks(): List<SavedNetwork> =
        listOf(
            SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh"), enabled = true),
            SavedNetwork(id = "id-2", config = NetworkConfig(networkName = "home-nas"), enabled = true),
            SavedNetwork(id = "id-3", config = NetworkConfig(networkName = "lab-cluster"), enabled = false),
        )

    @Test
    fun `selecting All networks previews ZIP entries and shows Share and Save without QR or Copy`() {
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = sampleNetworks(),
                        initialMode = TomlIoMode.Export,
                        lockMode = false,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Single-network scope shows QR Code, Copy, and Save
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_save)).assertIsDisplayed()

        val allNetworksLabel = context.getString(R.string.toml_export_all)
        composeRule.onNodeWithText(allNetworksLabel).assertIsDisplayed().performClick()
        val zipContentsTitle = context.getString(R.string.toml_zip_contents_title)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(zipContentsTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(zipContentsTitle).assertIsDisplayed()
        composeRule.onNodeWithText("office-mesh.toml").assertIsDisplayed()
        composeRule.onNodeWithText("home-nas.toml").assertIsDisplayed()
        composeRule.onNodeWithText("lab-cluster.toml").assertIsDisplayed()
        composeRule.onNodeWithText(TomlZipCodec.MANIFEST_FILE_NAME).assertIsDisplayed()

        // ZIP scope hides QR Code and Copy and shows Share + Save in the bottom bar
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertDoesNotExist()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_share)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule
            .onNode(hasText(context.getString(R.string.common_save)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_secret_locked_title)).assertDoesNotExist()

        // Switching back to a single network restores QR Code and Copy
        composeRule.onNodeWithText("office-mesh").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertIsDisplayed()
    }

    @Test
    fun `ZIP excludes device ID copy avoids raw instance_id in English`() {
        val label = context.getString(R.string.toml_zip_excludes_instance_id)
        assertFalse(label.contains("instance_id", ignoreCase = true))
        assertFalse(label.contains("instance id", ignoreCase = true))
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun `ZIP excludes device ID copy uses plain Chinese without instance_id`() {
        val label = context.getString(R.string.toml_zip_excludes_instance_id)
        assertEquals("不含本机设备标识", label)
        assertFalse(label.contains("instance_id", ignoreCase = true))
    }

    @Test
    fun `All networks chip is hidden for single network`() {
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = listOf(sampleNetworks().first()),
                        initialMode = TomlIoMode.Export,
                        lockMode = false,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.toml_export_all)).assertDoesNotExist()
    }

    @Test
    fun `readImportFileFromStream auto-detects ZIP archive vs plain TOML`() =
        runBlocking {
            val archive = TomlZipCodec.encode(sampleNetworks())
            val zipResult =
                readImportFileFromStream {
                    ByteArrayInputStream(archive.zipBytes)
                }.getOrThrow()
            assertTrue(zipResult is OpenedImportFile.ZipArchive)
            assertEquals(3, (zipResult as OpenedImportFile.ZipArchive).archive.entries.size)

            val plainToml = "[network_identity]\nnetwork_name = \"single-net\"\n"
            val tomlResult =
                readImportFileFromStream {
                    ByteArrayInputStream(plainToml.toByteArray(Charsets.UTF_8))
                }.getOrThrow()
            assertTrue(tomlResult is OpenedImportFile.SingleToml)
            assertEquals(plainToml, (tomlResult as OpenedImportFile.SingleToml).content)
        }

    @Test
    fun `batch import review displays ready, duplicate, error badges and toggles selection`() {
        val rawZip =
            ByteArrayOutputStream()
                .apply {
                    ZipOutputStream(this).use { zos ->
                        zos.putNextEntry(ZipEntry("new-a.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"new-a\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry("dup.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"existing-net\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry("broken.toml"))
                        zos.write("network_name = [unclosed".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }
                }.toByteArray()

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()
        val items =
            buildBatchImportItems(
                archive = decoded,
                existingNetworkNames = setOf("existing-net"),
                fallbackError = "Parse failed",
            )
        assertEquals(3, items.size)
        assertTrue(items[0].status is BatchImportItemStatus.Ready)
        assertTrue(items[1].status is BatchImportItemStatus.Duplicate)
        assertTrue(items[2].status is BatchImportItemStatus.Error)

        var confirmed = 0
        composeRule.setContent {
            EasyTierTheme {
                var selected by remember { mutableStateOf(setOf("new-a.toml")) }
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    ImportContent(
                        value = TextFieldValue(""),
                        validation = ImportValidation.Empty,
                        batchArchiveName = "backup.zip",
                        batchItems = items,
                        selectedBatchEntries = selected,
                        palette = LightTomlPalette,
                        onValueChange = {},
                        onToggleBatchEntry = { key ->
                            selected = if (key in selected) selected - key else selected + key
                        },
                        onToggleAllBatchEntries = {},
                        onScanQr = {},
                        onPickFile = {},
                        onPasteClipboard = {},
                        onConfirmImport = { confirmed++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("new-a").assertIsDisplayed()
        composeRule.onNodeWithText("existing-net").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_status_ready)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_status_duplicate)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_status_error)).assertIsDisplayed()

        val importBtn = composeRule.onNode(hasText(context.getString(R.string.toml_zip_import_action, 1)) and hasClickAction())
        importBtn.assertIsEnabled().performClick()
        assertEquals(1, confirmed)

        // Uncheck the single ready row -> button becomes disabled
        composeRule.onNodeWithText("new-a").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_zip_import_action, 0)) and hasClickAction())
            .assertIsNotEnabled()
    }

    @Test
    fun `buildBatchImportItems distinguishes device and intra-archive duplicates across policies`() {
        val rawZip =
            ByteArrayOutputStream()
                .apply {
                    ZipOutputStream(this).use { zos ->
                        zos.putNextEntry(ZipEntry("office.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"office\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry("office-copy.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"office\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry("office-2.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"office-2\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry("fresh.toml"))
                        zos.write("[network_identity]\nnetwork_name = \"fresh\"\n".toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }
                }.toByteArray()

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()

        // Skip policy (default)
        val skipItems =
            buildBatchImportItems(
                archive = decoded,
                existingNetworkNames = setOf("office"),
                fallbackError = "Parse failed",
                duplicatePolicy = BatchDuplicatePolicy.Skip,
            )
        assertEquals(BatchImportItemStatus.Duplicate(BatchDuplicateSource.ExistingDevice), skipItems[0].status)
        assertEquals(BatchImportItemStatus.Duplicate(BatchDuplicateSource.IntraArchive), skipItems[1].status)
        assertEquals(BatchImportItemStatus.Ready, skipItems[2].status)
        assertEquals(BatchImportItemStatus.Ready, skipItems[3].status)
        assertFalse(skipItems[0].status.isSelectable)
        assertFalse(skipItems[1].status.isSelectable)

        // Replace policy: device collision becomes Replace, intra-archive repeat stays Duplicate (unselectable)
        val replaceItems =
            buildBatchImportItems(
                archive = decoded,
                existingNetworkNames = setOf("office"),
                fallbackError = "Parse failed",
                duplicatePolicy = BatchDuplicatePolicy.Replace,
            )
        assertEquals(BatchImportItemStatus.Replace("office"), replaceItems[0].status)
        assertEquals(BatchImportItemStatus.Duplicate(BatchDuplicateSource.IntraArchive), replaceItems[1].status)
        assertEquals(BatchImportItemStatus.Ready, replaceItems[2].status)
        assertEquals(BatchImportItemStatus.Ready, replaceItems[3].status)
        assertTrue(replaceItems[0].status.isSelectable)
        assertFalse(replaceItems[1].status.isSelectable)

        // Rename policy: both device & intra-archive duplicates get unique names avoiding existing & archive names
        val renameItems =
            buildBatchImportItems(
                archive = decoded,
                existingNetworkNames = setOf("office"),
                fallbackError = "Parse failed",
                duplicatePolicy = BatchDuplicatePolicy.Rename,
            )
        assertEquals(
            BatchImportItemStatus.Rename("office-3", BatchDuplicateSource.ExistingDevice),
            renameItems[0].status,
        )
        assertEquals(
            BatchImportItemStatus.Rename("office-4", BatchDuplicateSource.IntraArchive),
            renameItems[1].status,
        )
        assertEquals(BatchImportItemStatus.Ready, renameItems[2].status)
        assertEquals(BatchImportItemStatus.Ready, renameItems[3].status)
        assertTrue(renameItems.all { it.status.isSelectable })
    }

    @Test
    fun `all-duplicate ZIP shows conflict policy control and activates import on Replace or Rename`() {
        val existing = sampleNetworks().take(2)
        val encoded = TomlZipCodec.encode(existing)
        val decoded = TomlZipCodec.decode(ByteArrayInputStream(encoded.zipBytes)).getOrThrow()

        val emittedBatches = mutableListOf<List<BatchImportNetwork>>()
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = existing,
                        initialMode = TomlIoMode.Import,
                        initialBatchArchive = decoded,
                        initialBatchArchiveName = "restore.zip",
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                        onBatchImported = { emittedBatches.add(it) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Opens directly in batch review mode with conflict policy control visible
        composeRule.onNodeWithText("restore.zip").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_conflict_policy_label)).assertIsDisplayed()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_zip_import_action, 0)) and hasClickAction())
            .assertIsNotEnabled()

        // Switch to Replace -> duplicates become selected and import button activates
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_policy_replace)).performClick()
        composeRule.waitForIdle()
        val importTwoBtn =
            composeRule.onNode(hasText(context.getString(R.string.toml_zip_import_action, 2)) and hasClickAction())
        importTwoBtn.assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(1, emittedBatches.size)
        assertEquals(2, emittedBatches[0].size)
        assertTrue(emittedBatches[0].all { it.replaceExisting })
        assertEquals(listOf("office-mesh", "home-nas"), emittedBatches[0].map { it.config.networkName })

        // Switch to Rename -> planned unique names shown on rows and emitted with replaceExisting = false
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_policy_rename)).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_zip_rename_target, "office-mesh-2"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_zip_rename_target, "home-nas-2"))
            .assertIsDisplayed()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_zip_import_action, 2)) and hasClickAction())
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, emittedBatches.size)
        assertTrue(emittedBatches[1].none { it.replaceExisting })
        assertEquals(listOf("office-mesh-2", "home-nas-2"), emittedBatches[1].map { it.config.networkName })
    }

    @Test
    fun `batch import review displays TOML parse warnings inline before import`() {
        val rawZip =
            ByteArrayOutputStream()
                .apply {
                    ZipOutputStream(this).use { zos ->
                        zos.putNextEntry(ZipEntry("warn-net.toml"))
                        zos.write(
                            """
                            [network_identity]
                            network_name = "warn-net"
                            [[proxy_network]]
                            cidr = ""
                            """.trimIndent().toByteArray(Charsets.UTF_8),
                        )
                        zos.closeEntry()
                    }
                }.toByteArray()
        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        initialBatchArchive = decoded,
                        initialBatchArchiveName = "warn-backup.zip",
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("warn-net").assertIsDisplayed()
        composeRule.onNodeWithText("proxy_network[1]", substring = true).assertIsDisplayed()
    }

    @Test
    fun `initialBatchArchive renders batch preview with archive name, entries, and enabled import action`() {
        val encoded = TomlZipCodec.encode(sampleNetworks().take(2))
        val decoded = TomlZipCodec.decode(ByteArrayInputStream(encoded.zipBytes)).getOrThrow()

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        initialBatchArchive = decoded,
                        initialBatchArchiveName = "home-backup.zip",
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("home-backup.zip").assertIsDisplayed()
        composeRule.onNodeWithText("office-mesh").assertIsDisplayed()
        composeRule.onNodeWithText("home-nas").assertIsDisplayed()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_zip_import_action, 2)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `resolveBatchImportedNetworks preserves id, instanceId, and createdAt on replace and persists all via saveAll`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dataStore =
                PreferenceDataStoreFactory.create(
                    scope = TestScope(dispatcher + SupervisorJob()),
                    produceFile = { File(tempFolder.root, "batch_replace.preferences_pb") },
                )
            val repo =
                NetworksRepository(
                    dataStore = dataStore,
                    scope = backgroundScope,
                    decodeDispatcher = dispatcher,
                )

            val existing =
                SavedNetwork(
                    id = "saved-id-1",
                    config =
                        NetworkConfig(
                            instanceId = "inst-preserved-1",
                            networkName = "office-mesh",
                            networkSecret = "old-secret",
                        ),
                    enabled = true,
                    createdAt = 1_000L,
                    updatedAt = 2_000L,
                )
            repo.save(existing)

            val batch =
                listOf(
                    BatchImportNetwork(
                        config = NetworkConfig(networkName = "office-mesh", networkSecret = "new-secret"),
                        enabled = false,
                        replaceExisting = true,
                    ),
                    BatchImportNetwork(
                        config = NetworkConfig(networkName = "office-mesh-2", networkSecret = "copy-secret"),
                        enabled = true,
                        replaceExisting = false,
                    ),
                )

            val resolved =
                resolveBatchImportedNetworks(
                    batch = batch,
                    currentNetworks = repo.getAll(),
                    nowMillis = 9_000L,
                )
            assertEquals(1, resolved.replacedCount)
            assertEquals(1, resolved.createdCount)
            assertEquals(0, resolved.skippedCount)

            repo.saveAll(resolved.toSave)
            val stored = repo.getAll()
            assertEquals(2, stored.size)

            val replaced = stored.first { it.config.networkName == "office-mesh" }
            assertEquals("saved-id-1", replaced.id)
            assertEquals("inst-preserved-1", replaced.config.instanceId)
            assertEquals("new-secret", replaced.config.networkSecret)
            assertEquals(1_000L, replaced.createdAt)
            assertEquals(9_000L, replaced.updatedAt)
            assertFalse(replaced.enabled)

            val created = stored.first { it.config.networkName == "office-mesh-2" }
            assertNotEquals("saved-id-1", created.id)
            assertEquals("copy-secret", created.config.networkSecret)
            assertTrue(created.enabled)
        }

    @Test
    fun `selective export with two or more network IDs previews only that subset ZIP under lockMode`() {
        val allNetworks = sampleNetworks()
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = allNetworks,
                        initialMode = TomlIoMode.Export,
                        selectedExportNetworkIds = listOf("id-1", "id-3"),
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }

        val zipContentsTitle = context.getString(R.string.toml_zip_contents_title)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(zipContentsTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("office-mesh.toml").assertIsDisplayed()
        composeRule.onNodeWithText("lab-cluster.toml").assertIsDisplayed()
        composeRule.onNodeWithText("home-nas.toml").assertDoesNotExist()
        composeRule.onNodeWithText(TomlZipCodec.MANIFEST_FILE_NAME).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertDoesNotExist()
        composeRule
            .onNode(hasText(context.getString(R.string.toml_share)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule
            .onNode(hasText(context.getString(R.string.common_save)) and hasClickAction())
            .assertIsDisplayed()
            .assertIsEnabled()
    }

    @Test
    fun `selective export with single network ID uses single TOML mode`() {
        val allNetworks = sampleNetworks()
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = allNetworks,
                        initialMode = TomlIoMode.Export,
                        selectedExportNetworkIds = listOf("id-2"),
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("home-nas.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("home-nas.toml").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_zip_contents_title)).assertDoesNotExist()
    }
}
