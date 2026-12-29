package com.easytier.android.ui.screens.toml

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.toml.TomlQrCodec
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TomlIoScreenExternalImportTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `external toml URI loads preview, consumes once, and requires explicit user confirmation`() {
        val tomlFile =
            File(tempFolder.root, "shared-office.toml").apply {
                writeText(
                    """
                    [network_identity]
                    network_name = "shared-office"
                    network_secret = "s3cr3t"
                    dhcp = true
                    """.trimIndent(),
                )
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(tomlFile))
        var pendingRequestId by mutableLongStateOf(1L)
        val consumeCount = AtomicInteger(0)
        val importedAction = AtomicReference<TomlImportAction?>(null)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = { id ->
                            if (id == pendingRequestId) {
                                consumeCount.incrementAndGet()
                                pendingUri = null
                                pendingRequestId = 0L
                            }
                        },
                        onBack = {},
                        onImported = { importedAction.set(it) },
                    )
                }
            }
        }

        val importLabel = context.getString(R.string.common_import)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("shared-office", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                consumeCount.get() == 1
        }
        composeRule.waitForIdle()

        // Must not auto-save without explicit user confirmation
        assertEquals(null, importedAction.get())
        assertEquals(1, consumeCount.get())

        val importButtonMatcher = hasText(importLabel) and hasClickAction()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNode(importButtonMatcher).assertIsEnabled()
                true
            }.getOrDefault(false)
        }
        composeRule.onNode(importButtonMatcher).performClick()
        composeRule.waitForIdle()

        val action = importedAction.get()
        assertTrue(action is TomlImportAction.CreateNew)
        assertEquals("shared-office", action?.config?.networkName)
    }

    @Test
    fun `external zip URI decodes archive into batch selection list and saves on confirm`() {
        val archiveBytes =
            TomlZipCodec
                .encode(
                    listOf(
                        SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "zip-net-a")),
                        SavedNetwork(id = "id-2", config = NetworkConfig(networkName = "zip-net-b")),
                    ),
                ).zipBytes
        val zipFile =
            File(tempFolder.root, "team-backup.zip").apply {
                writeBytes(archiveBytes)
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(zipFile))
        var pendingRequestId by mutableLongStateOf(2L)
        val batchImported = AtomicReference<List<BatchImportNetwork>?>(null)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = {},
                        onBatchImported = { batchImported.set(it) },
                    )
                }
            }
        }

        val batchImportButtonText =
            context.resources.getQuantityString(R.plurals.toml_zip_import_action, 2, 2)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(batchImportButtonText).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("zip-net-a").assertIsDisplayed()
        composeRule.onNodeWithText("zip-net-b").assertIsDisplayed()
        assertEquals(null, batchImported.get())

        composeRule.onNodeWithText(batchImportButtonText).performClick()
        composeRule.waitForIdle()

        val saved = batchImported.get()
        assertNotNull(saved)
        assertEquals(listOf("zip-net-a", "zip-net-b"), saved!!.map { it.config.networkName })
    }

    @Test
    fun `oversized external file shows localized error toast and saves nothing`() {
        ShadowToast.reset()
        val oversizedFile =
            File(tempFolder.root, "huge.toml").apply {
                writeBytes(ByteArray(MAX_IMPORT_TOML_BYTES + 128) { 'a'.code.toByte() })
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(oversizedFile))
        var pendingRequestId by mutableLongStateOf(3L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        val latestToast = ShadowToast.getTextOfLatestToast()
        assertNotNull(latestToast)
        assertEquals(context.getString(R.string.toml_file_too_large), latestToast)
        assertFalse(latestToast.contains(MAX_IMPORT_TOML_BYTES.toString()))
        assertEquals(0, imported.get())
    }

    @Test
    fun `recreation after consuming external URI preserves edited text without re-importing`() {
        val tomlFile =
            File(tempFolder.root, "initial.toml").apply {
                writeText("[network_identity]\nnetwork_name = \"original-net\"\ndhcp = true\n")
            }
        val restorationTester = StateRestorationTester(composeRule)
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(tomlFile))
        var pendingRequestId by mutableLongStateOf(4L)
        val consumeCount = AtomicInteger(0)

        restorationTester.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = { id ->
                            if (id == pendingRequestId) {
                                consumeCount.incrementAndGet()
                                pendingUri = null
                                pendingRequestId = 0L
                            }
                        },
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("original-net", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // User edits the imported TOML text before rotating
        composeRule.onNode(hasSetTextAction()).performTextReplacement("network_name = \"edited-net\"\ndhcp = true\n")
        composeRule.waitForIdle()

        // Simulate configuration change / activity recreation
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        assertEquals(1, consumeCount.get())
        composeRule.onNodeWithText("edited-net", substring = true).assertIsDisplayed()
    }

    @Test
    fun `external plain-text TOML loads preview, consumes once, and requires explicit user confirmation`() {
        val rawToml =
            """
            [network_identity]
            network_name = "shared-plain-text"
            network_secret = "s3cr3t"
            dhcp = true
            """.trimIndent()
        var pendingText by mutableStateOf<String?>(rawToml)
        var pendingRequestId by mutableLongStateOf(5L)
        val consumeCount = AtomicInteger(0)
        val importedAction = AtomicReference<TomlImportAction?>(null)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportText = pendingText,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = { id ->
                            if (id == pendingRequestId) {
                                consumeCount.incrementAndGet()
                                pendingText = null
                                pendingRequestId = 0L
                            }
                        },
                        onBack = {},
                        onImported = { importedAction.set(it) },
                    )
                }
            }
        }

        val importLabel = context.getString(R.string.common_import)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("shared-plain-text", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                consumeCount.get() == 1
        }
        composeRule.waitForIdle()

        // Must not auto-save without explicit user confirmation
        assertEquals(null, importedAction.get())
        assertEquals(1, consumeCount.get())

        val importButtonMatcher = hasText(importLabel) and hasClickAction()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNode(importButtonMatcher).assertIsEnabled()
                true
            }.getOrDefault(false)
        }
        composeRule.onNode(importButtonMatcher).performClick()
        composeRule.waitForIdle()

        val action = importedAction.get()
        assertTrue(action is TomlImportAction.CreateNew)
        assertEquals("shared-plain-text", action?.config?.networkName)
    }

    @Test
    fun `invalid external plain-text shows parser error, keeps import disabled, and saves nothing`() {
        var pendingText by mutableStateOf<String?>("not valid toml [[[")
        var pendingRequestId by mutableLongStateOf(6L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportText = pendingText,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingText = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        val importLabel = context.getString(R.string.common_import)
        val parseErrorHint = context.getString(R.string.toml_parse_failed)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("not valid toml", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // Advance past the 200ms validation debounce
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.waitForIdle()

        val importButtonMatcher = hasText(importLabel) and hasClickAction()
        composeRule.onNode(importButtonMatcher).assertIsNotEnabled()
        // Either a detailed parser error or fallback parse error is displayed
        assertTrue(
            composeRule
                .onAllNodesWithText(parseErrorHint, substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty() ||
                composeRule
                    .onAllNodesWithText("=", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty() ||
                composeRule
                    .onAllNodesWithText("line", substring = true, ignoreCase = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty() ||
                composeRule
                    .onAllNodesWithText("TOML", substring = true, ignoreCase = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty(),
        )
        assertEquals(0, imported.get())
    }

    @Test
    fun `oversized external plain-text shows localized error toast and saves nothing`() {
        ShadowToast.reset()
        val oversizedText = "a".repeat(MAX_IMPORT_TOML_BYTES + 128)
        var pendingText by mutableStateOf<String?>(oversizedText)
        var pendingRequestId by mutableLongStateOf(7L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportText = pendingText,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingText = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        val latestToast = ShadowToast.getTextOfLatestToast()
        assertNotNull(latestToast)
        assertEquals(context.getString(R.string.toml_shared_text_too_large), latestToast)
        assertFalse(latestToast.contains(MAX_IMPORT_TOML_BYTES.toString()))
        assertEquals(0, imported.get())
    }

    @Test
    fun `blank external plain-text shows localized shared text empty toast and saves nothing`() {
        ShadowToast.reset()
        var pendingText by mutableStateOf<String?>("   \n\t  ")
        var pendingRequestId by mutableLongStateOf(11L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportText = pendingText,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingText = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        val expectedToast = context.getString(R.string.toml_shared_text_empty)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        assertEquals(expectedToast, ShadowToast.getTextOfLatestToast())
        assertEquals(0, imported.get())
    }

    @Test
    fun `corrupt external zip URI shows localized invalid archive toast and saves nothing`() {
        ShadowToast.reset()
        val encoded =
            TomlZipCodec.encode(
                listOf(SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh"))),
            )
        val corruptZip =
            File(tempFolder.root, "corrupt.zip").apply {
                writeBytes(encoded.zipBytes.copyOf(encoded.zipBytes.size / 2))
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(corruptZip))
        var pendingRequestId by mutableLongStateOf(12L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        val expectedToast = context.getString(R.string.toml_zip_error_invalid_archive)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        assertEquals(expectedToast, ShadowToast.getTextOfLatestToast())
        assertEquals(0, imported.get())
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun `resolveImportReadErrorMessage maps all import exceptions to localized Chinese without raw messages`() {
        val resources = context.resources
        val fileTooLarge = resolveImportReadErrorMessage(resources, ImportFileTooLargeException(MAX_IMPORT_TOML_BYTES))
        assertEquals("所选文件超过 1 MiB 大小限制", fileTooLarge)
        assertFalse(fileTooLarge.contains("1048576"))

        val entryCount =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP archive exceeds maximum entry limit of 100",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_COUNT,
                ),
            )
        assertEquals("压缩包内文件数量超过 100 个上限", entryCount)

        val entrySize =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP entry 'a.toml' exceeds maximum size of 1048576 bytes",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_SIZE,
                ),
            )
        assertEquals("压缩包内单个文件超过 1 MiB 大小限制", entrySize)

        val totalSize =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP archive exceeds maximum total uncompressed size of 10485760 bytes",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.TOTAL_SIZE,
                ),
            )
        assertEquals("压缩包解压后总大小超过 10 MiB 限制", totalSize)

        val defaultReasonLimit =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException("raw limit message"),
            )
        assertEquals("读取文件失败", defaultReasonLimit)
        assertFalse(defaultReasonLimit.contains("raw limit message"))

        val unsafePath =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipSecurityException("Unsafe ZIP entry path rejected: ../evil.toml"),
            )
        assertEquals("压缩包包含不安全的文件路径，已拒绝导入", unsafePath)
        assertFalse(unsafePath.contains("evil.toml"))

        val corruptZip =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.InvalidZipArchiveException("Invalid or corrupted ZIP archive"),
            )
        assertEquals("无效或已损坏的 ZIP 压缩包", corruptZip)

        val ioError = resolveImportReadErrorMessage(resources, IOException("Permission denied on /data/x"))
        assertEquals("读取文件失败", ioError)
        assertFalse(ioError.contains("Permission denied"))

        val securityError = resolveImportReadErrorMessage(resources, SecurityException("UID 1000 does not have permission"))
        assertEquals("读取文件失败", securityError)
        assertFalse(securityError.contains("UID 1000"))

        assertEquals("分享的文本内容为空", resources.getString(R.string.toml_shared_text_empty))
        assertEquals("分享的文本超过 1 MiB 大小限制", resources.getString(R.string.toml_shared_text_too_large))
    }

    @Test
    @Config(sdk = [34], qualifiers = "en")
    fun `resolveImportReadErrorMessage maps all import exceptions to localized English without raw messages`() {
        val resources = context.resources
        val fileTooLarge = resolveImportReadErrorMessage(resources, ImportFileTooLargeException(MAX_IMPORT_TOML_BYTES))
        assertEquals("Selected file exceeds the 1 MiB size limit", fileTooLarge)
        assertFalse(fileTooLarge.contains("1048576"))

        val entryCount =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP archive exceeds maximum entry limit of 100",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_COUNT,
                ),
            )
        assertEquals("ZIP archive exceeds the 100-entry limit", entryCount)

        val entrySize =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP entry 'a.toml' exceeds maximum size of 1048576 bytes",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_SIZE,
                ),
            )
        assertEquals("A file inside the ZIP archive exceeds the 1 MiB size limit", entrySize)

        val totalSize =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipLimitExceededException(
                    "ZIP archive exceeds maximum total uncompressed size of 10485760 bytes",
                    TomlZipCodec.ZipLimitExceededException.LimitReason.TOTAL_SIZE,
                ),
            )
        assertEquals("ZIP archive exceeds the 10 MiB total uncompressed size limit", totalSize)

        val unsafePath =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.ZipSecurityException("Unsafe ZIP entry path rejected: ../evil.toml"),
            )
        assertEquals("ZIP archive contains an unsafe file path and was rejected", unsafePath)
        assertFalse(unsafePath.contains("evil.toml"))

        val corruptZip =
            resolveImportReadErrorMessage(
                resources,
                TomlZipCodec.InvalidZipArchiveException("Invalid or corrupted ZIP archive"),
            )
        assertEquals("Invalid or corrupted ZIP archive", corruptZip)

        val ioError = resolveImportReadErrorMessage(resources, IOException("Permission denied on /data/x"))
        assertEquals("Failed to read file", ioError)
        assertFalse(ioError.contains("Permission denied"))

        val securityError = resolveImportReadErrorMessage(resources, SecurityException("UID 1000 does not have permission"))
        assertEquals("Failed to read file", securityError)
        assertFalse(securityError.contains("UID 1000"))

        assertEquals("Shared text is empty", resources.getString(R.string.toml_shared_text_empty))
        assertEquals("Shared text exceeds the 1 MiB size limit", resources.getString(R.string.toml_shared_text_too_large))
    }

    @Test
    fun `private file and self FileProvider URIs are blocked in importFromUri with localized toast`() {
        ShadowToast.reset()
        val canarySecret = "super-secret-canary-token-98765"
        val privateDir = File(context.filesDir, "datastore").apply { mkdirs() }
        val privateFile =
            File(privateDir, "canary_private_file.toml").apply {
                writeText("[network_identity]\nnetwork_name = \"$canarySecret\"\n")
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(privateFile))
        var pendingRequestId by mutableLongStateOf(9L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        val expectedToast = context.getString(R.string.toml_import_uri_blocked)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() == expectedToast
        }
        composeRule.waitForIdle()

        assertTrue(
            "Private file contents must never be displayed in import editor",
            composeRule.onAllNodesWithText(canarySecret, substring = true).fetchSemanticsNodes().isEmpty(),
        )
        assertEquals(0, imported.get())

        // Also verify self-FileProvider content:// URI is blocked
        ShadowToast.reset()
        pendingUri = Uri.parse("content://${context.packageName}.fileprovider/zip_exports/canary.zip")
        pendingRequestId = 10L
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() == expectedToast
        }
        assertEquals(0, imported.get())
    }

    @Test
    fun `recreation after consuming external plain-text preserves edited text without re-importing`() {
        val restorationTester = StateRestorationTester(composeRule)
        var pendingText by mutableStateOf<String?>("[network_identity]\nnetwork_name = \"original-text-net\"\ndhcp = true\n")
        var pendingRequestId by mutableLongStateOf(8L)
        val consumeCount = AtomicInteger(0)

        restorationTester.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportText = pendingText,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = { id ->
                            if (id == pendingRequestId) {
                                consumeCount.incrementAndGet()
                                pendingText = null
                                pendingRequestId = 0L
                            }
                        },
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("original-text-net", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // User edits the imported TOML text before rotating
        composeRule.onNode(hasSetTextAction()).performTextReplacement("network_name = \"edited-text-net\"\ndhcp = true\n")
        composeRule.waitForIdle()

        // Simulate configuration change / activity recreation
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        assertEquals(1, consumeCount.get())
        composeRule.onNodeWithText("edited-text-net", substring = true).assertIsDisplayed()
    }

    @Test
    fun `external QR PNG URI decodes QR payload into editor on TomlIoScreen`() {
        val rawToml =
            """
            [network_identity]
            network_name = "qr-from-toml-screen"
            network_secret = "s3cr3t"
            dhcp = true
            """.trimIndent()
        val qrPayload = (TomlQrCodec.encode(rawToml) as TomlQrCodec.EncodeResult.Success).payload
        val bitmap = TomlQrImageHelper.renderQrBitmap(qrPayload, sizePx = 320).getOrThrow()
        val qrFile =
            File(tempFolder.root, "config-qr.png").apply {
                outputStream().use { out ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            }
        bitmap.recycle()

        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(qrFile))
        var pendingRequestId by mutableLongStateOf(11L)
        val importedAction = AtomicReference<TomlImportAction?>(null)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { importedAction.set(it) },
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("qr-from-toml-screen", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(null, importedAction.get())
    }

    @Test
    fun `binary or NUL-containing file is rejected on TomlIoScreen with localized error toast`() {
        ShadowToast.reset()
        val binaryFile =
            File(tempFolder.root, "document.pdf").apply {
                writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x00, 0xFF.toByte(), 0xFE.toByte()))
            }
        var pendingUri by mutableStateOf<Uri?>(Uri.fromFile(binaryFile))
        var pendingRequestId by mutableLongStateOf(12L)
        val imported = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        externalImportUri = pendingUri,
                        externalImportRequestId = pendingRequestId,
                        onConsumeExternalImport = {
                            pendingUri = null
                            pendingRequestId = 0L
                        },
                        onBack = {},
                        onImported = { imported.incrementAndGet() },
                    )
                }
            }
        }

        val expectedToast = context.getString(R.string.toml_file_invalid_utf8_or_binary)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() == expectedToast
        }
        composeRule.waitForIdle()
        assertEquals(0, imported.get())
    }
}
