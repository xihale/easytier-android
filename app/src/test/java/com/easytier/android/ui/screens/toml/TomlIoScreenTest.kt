package com.easytier.android.ui.screens.toml

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ResolvedImport
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.resolveImportedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TomlIoScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun sampleNetworks(): List<SavedNetwork> =
        listOf(
            SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "alpha-net")),
            SavedNetwork(id = "id-2", config = NetworkConfig(networkName = "beta-net")),
            SavedNetwork(id = "id-3", config = NetworkConfig(networkName = "gamma-net")),
        )

    @Test
    fun `export with three networks renders selectable ScopeChips and updates preview`() {
        val networks = sampleNetworks()
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = networks,
                        initialMode = TomlIoMode.Export,
                        lockMode = false,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // All three ScopeChip items are rendered and defaults to first network
        composeRule.onNodeWithText("alpha-net").assertIsDisplayed()
        composeRule.onNodeWithText("beta-net").assertIsDisplayed()
        composeRule.onNodeWithText("gamma-net").assertIsDisplayed()
        composeRule.onNodeWithText("alpha-net.toml").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onNodeWithText("network_name = \"alpha-net\"", substring = true)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .single()
                .spanStyles
                .isNotEmpty()
        }

        // Tap second chip -> updates filename and TOML preview
        composeRule.onNodeWithText("beta-net").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("beta-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("beta-net.toml").assertIsDisplayed()
        composeRule.onNodeWithText("network_name = \"beta-net\"", substring = true).assertIsDisplayed()

        // Tap third chip -> updates filename and TOML preview
        composeRule.onNodeWithText("gamma-net").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("gamma-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("gamma-net.toml").assertIsDisplayed()
        composeRule.onNodeWithText("network_name = \"gamma-net\"", substring = true).assertIsDisplayed()
    }

    @Test
    fun `export with lockMode hides ScopeChips and stays locked to initialNetworkId`() {
        val networks = sampleNetworks()
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = networks,
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = "id-2",
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("beta-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("beta-net.toml").assertIsDisplayed()
        composeRule.onNodeWithText("alpha-net").assertDoesNotExist()
        composeRule.onNodeWithText("gamma-net").assertDoesNotExist()
    }

    @Test
    fun `buildExportPayload always produces single valid round-trippable TOML document`() {
        val networks = sampleNetworks()
        for (scope in listOf("id-1", "id-2", "id-3", "__ALL__", "unknown")) {
            val payload = buildExportPayload(networks, scope)
            assertFalse("Must never emit easytier-all.toml", payload.fileName == "easytier-all.toml")
            val parsed = TomlImporter.parse(payload.toml)
            assertTrue(
                "Exported TOML for scope=$scope must parse cleanly: ${parsed.exceptionOrNull()}",
                parsed.isSuccess,
            )
        }
        assertEquals("beta-net.toml", buildExportPayload(networks, "id-2").fileName)
        assertEquals("beta-net", TomlImporter.parse(buildExportPayload(networks, "id-2").toml).getOrThrow().networkName)
    }

    @Test
    fun `import draft text and cursor selection survive state restoration`() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val draft = "[network_identity]\nnetwork_name = \"draft-net\""
        val editor = composeRule.onNode(hasSetTextAction())
        editor.performTextInput(draft)
        editor.performTextInputSelection(TextRange(10, 10))
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val restoredNode = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertEquals(draft, restoredNode.config[SemanticsProperties.EditableText].text)
        assertEquals(TextRange(10, 10), restoredNode.config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun `malformed proxy_network and port_forward entries display warnings before import`() {
        val tomlWithInvalidEntries =
            """
            [network_identity]
            network_name = "warn-net"
            [[proxy_network]]
            cidr = ""
            [[port_forward]]
            bind_addr = "127.0.0.1:8080"
            """.trimIndent()

        var imported: TomlImportAction? = null
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        initialImportText = tomlWithInvalidEntries,
                        lockMode = true,
                        onBack = {},
                        onImported = { imported = it },
                    )
                }
            }
        }
        val detectedMsg = context.getString(R.string.toml_detected_network, "warn-net")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(detectedMsg).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(detectedMsg).assertIsDisplayed()
        composeRule.onNodeWithText("proxy_network[1]", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("port_forward[1]", substring = true).assertIsDisplayed()

        composeRule
            .onNode(hasText(context.getString(R.string.common_import)) and hasClickAction())
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(imported is TomlImportAction.CreateNew)
        assertEquals("warn-net", imported?.config?.networkName)
    }

    @Test
    fun `duplicate networkName shows warning opens dialog validates rename inline and imports renamed config`() {
        val existing = sampleNetworks()
        val duplicateToml =
            """
            [network_identity]
            network_name = "alpha-net"
            network_secret = "updated-secret"
            """.trimIndent()

        var importedAction: TomlImportAction? = null
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = existing,
                        initialMode = TomlIoMode.Import,
                        initialImportText = duplicateToml,
                        lockMode = true,
                        onBack = {},
                        onImported = { importedAction = it },
                    )
                }
            }
        }
        val expectedBanner = context.getString(R.string.toml_duplicate_banner, "alpha-net")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(expectedBanner).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedBanner).assertIsDisplayed()
        composeRule
            .onNode(hasText(context.getString(R.string.common_import)) and hasClickAction())
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        // Resolution dialog opens with Rename pre-filled as "alpha-net-2"
        composeRule
            .onNodeWithText(context.getString(R.string.toml_duplicate_dialog_title))
            .assertIsDisplayed()
        val dialogInput = composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        assertEquals("alpha-net-2", dialogInput.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        val dialogImportButton =
            composeRule.onNode(
                hasText(context.getString(R.string.common_import)) and hasClickAction() and hasAnyAncestor(isDialog()),
            )

        // Blank name -> inline error, dialog stays open, no import callback
        dialogInput.performTextClearance()
        dialogImportButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.editor_err_empty_name)).assertIsDisplayed()
        assertEquals(null, importedAction)

        // Existing name -> inline error, dialog stays open, no import callback
        dialogInput.performTextInput("beta-net")
        dialogImportButton.performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_duplicate_name_exists, "beta-net"))
            .assertIsDisplayed()
        assertEquals(null, importedAction)

        // Unique name -> emits CreateNew with renamed network
        dialogInput.performTextClearance()
        dialogInput.performTextInput("alpha-net-custom")
        dialogImportButton.performClick()
        composeRule.waitForIdle()

        val createAction = importedAction as? TomlImportAction.CreateNew
        assertTrue("Expected CreateNew action", createAction != null)
        assertEquals("alpha-net-custom", createAction?.config?.networkName)
        assertEquals("updated-secret", createAction?.config?.networkSecret)
    }

    @Test
    fun `duplicate resolution dialog replace option emits ReplaceExisting action`() {
        val existing = sampleNetworks()
        val duplicateToml =
            """
            [network_identity]
            network_name = "alpha-net"
            network_secret = "replaced-secret"
            """.trimIndent()

        var importedAction: TomlImportAction? = null
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = existing,
                        initialMode = TomlIoMode.Import,
                        initialImportText = duplicateToml,
                        lockMode = true,
                        onBack = {},
                        onImported = { importedAction = it },
                    )
                }
            }
        }
        val expectedBanner = context.getString(R.string.toml_duplicate_banner, "alpha-net")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(expectedBanner).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(hasText(context.getString(R.string.common_import)) and hasClickAction())
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.toml_duplicate_replace_title, "alpha-net"))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNode(
                hasText(context.getString(R.string.common_import)) and hasClickAction() and hasAnyAncestor(isDialog()),
            ).performClick()
        composeRule.waitForIdle()

        val replaceAction = importedAction as? TomlImportAction.ReplaceExisting
        assertTrue("Expected ReplaceExisting action", replaceAction != null)
        assertEquals("alpha-net", replaceAction?.config?.networkName)
        assertEquals("replaced-secret", replaceAction?.config?.networkSecret)
    }

    @Test
    fun `suggestUniqueNetworkName increments suffix until unique`() {
        assertEquals(
            "default-2",
            suggestUniqueNetworkName("default", setOf("default")),
        )
        assertEquals(
            "default-4",
            suggestUniqueNetworkName("default", setOf("default", "default-2", "default-3")),
        )
        assertEquals(
            "fresh",
            suggestUniqueNetworkName("fresh", setOf("default")),
        )
    }

    @Test
    fun `resolveImportedNetwork preserves metadata on replace and falls back to new when deleted`() {
        val existing =
            SavedNetwork(
                id = "saved-id-1",
                config =
                    NetworkConfig(
                        instanceId = "inst-1",
                        networkName = "alpha-net",
                        networkSecret = "old-secret",
                    ),
                enabled = false,
                createdAt = 1_000L,
                updatedAt = 2_000L,
            )
        val incoming =
            NetworkConfig(
                instanceId = "incoming-inst",
                networkName = "alpha-net",
                networkSecret = "new-secret",
            )

        // Replace existing preserves id, enabled, createdAt, and instanceId
        val replaced =
            resolveImportedNetwork(
                action = TomlImportAction.ReplaceExisting(incoming),
                currentNetworks = listOf(existing),
                nowMillis = 9_999L,
            ) as ResolvedImport.ReadyToSave
        assertTrue(replaced.replaced)
        assertEquals("saved-id-1", replaced.network.id)
        assertEquals(false, replaced.network.enabled)
        assertEquals(1_000L, replaced.network.createdAt)
        assertEquals(9_999L, replaced.network.updatedAt)
        assertEquals("inst-1", replaced.network.config.instanceId)
        assertEquals("new-secret", replaced.network.config.networkSecret)

        // If existing was deleted before replace executes, fall back to creating a new SavedNetwork
        val fallback =
            resolveImportedNetwork(
                action = TomlImportAction.ReplaceExisting(incoming.copy(instanceId = null)),
                currentNetworks = emptyList(),
                nowMillis = 9_999L,
            ) as ResolvedImport.ReadyToSave
        assertFalse(fallback.replaced)
        assertNotEquals("saved-id-1", fallback.network.id)
        assertEquals(fallback.network.id, fallback.network.config.instanceId)
        assertEquals("alpha-net", fallback.network.config.networkName)

        // CreateNew still guards against duplicate name
        val conflict =
            resolveImportedNetwork(
                action = TomlImportAction.CreateNew(incoming),
                currentNetworks = listOf(existing),
            )
        assertEquals(ResolvedImport.DuplicateConflict("alpha-net"), conflict)
    }

    @Test
    fun `import editor updates cached gutter and settles after rapid edits`() {
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val editor = composeRule.onNode(hasSetTextAction())
        editor.performTextInput("[network_identity]\n")
        editor.performTextInput("network_name = \"rapid-net\"\n")
        editor.performTextInput("latency_first = true")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()

        val expectedText = "[network_identity]\nnetwork_name = \"rapid-net\"\nlatency_first = true"
        val editorNode = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertEquals(expectedText, editorNode.config[SemanticsProperties.EditableText].text)
        composeRule.onNodeWithText("1\n2\n3").assertIsDisplayed()
    }

    @Test
    fun `import editor above live highlight threshold preserves text and gutter`() {
        val oversizedToml =
            buildString(MAX_LIVE_HIGHLIGHT_CHARS + 512) {
                appendLine("[network_identity]")
                appendLine("network_name = \"large-net\"")
                var i = 0
                while (length <= MAX_LIVE_HIGHLIGHT_CHARS) {
                    appendLine("# padding line $i with extra characters to exceed live highlight limit")
                    i++
                }
            }
        assertTrue(oversizedToml.length > MAX_LIVE_HIGHLIGHT_CHARS)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TomlIoScreen(
                        networks = emptyList(),
                        initialMode = TomlIoMode.Import,
                        initialImportText = oversizedToml,
                        lockMode = true,
                        onBack = {},
                        onImported = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()

        val editorNode = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertEquals(oversizedToml, editorNode.config[SemanticsProperties.EditableText].text)
        val expectedGutter = LineNumberGutterCache.gutterText(countLines(oversizedToml))
        composeRule.onNodeWithText(expectedGutter).assertExists()
    }

    @Test
    fun `import mode defers export payload generation until switching to export off main thread`() {
        val mainThread = Looper.getMainLooper().thread
        val buildCount = AtomicInteger(0)
        val buildThread = AtomicReference<Thread?>()
        val networks = sampleNetworks()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExportPayloadBuilder provides { nets, scope ->
                        buildCount.incrementAndGet()
                        buildThread.set(Thread.currentThread())
                        buildExportPayload(nets, scope)
                    },
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = networks,
                            initialMode = TomlIoMode.Import,
                            lockMode = false,
                            onBack = {},
                            onImported = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, buildCount.get())

        composeRule.onNodeWithText(context.getString(R.string.common_export)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        assertEquals(1, buildCount.get())
        assertNotNull(buildThread.get())
        assertNotEquals(mainThread, buildThread.get())
        composeRule.onNodeWithText("network_name = \"alpha-net\"", substring = true).assertIsDisplayed()
    }

    @Test
    fun `export mode disables actions while loading without flashing empty state and shows empty state when no networks`() {
        val buildStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val networks = sampleNetworks()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExportPayloadBuilder provides { nets, scope ->
                        buildStarted.countDown()
                        allowFinish.await(5, TimeUnit.SECONDS)
                        buildExportPayload(nets, scope)
                    },
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = networks,
                            initialMode = TomlIoMode.Export,
                            lockMode = false,
                            onBack = {},
                            onImported = {},
                        )
                    }
                }
            }
        }
        assertTrue(buildStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        // While loading, do not flash empty state and keep export actions disabled.
        composeRule.onNodeWithText(context.getString(R.string.toml_export_empty)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share)).assertIsNotEnabled()
        composeRule
            .onNode(hasText(context.getString(R.string.common_save)) and hasClickAction())
            .assertIsNotEnabled()

        allowFinish.countDown()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share)).assertIsEnabled()
        composeRule
            .onNode(hasText(context.getString(R.string.common_save)) and hasClickAction())
            .assertIsEnabled()
    }

    @Test
    fun `export mode with empty networks immediately displays empty state`() {
        val buildCount = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExportPayloadBuilder provides { nets, scope ->
                        buildCount.incrementAndGet()
                        buildExportPayload(nets, scope)
                    },
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = emptyList(),
                            initialMode = TomlIoMode.Export,
                            lockMode = true,
                            onBack = {},
                            onImported = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, buildCount.get())
        composeRule.onNodeWithText(context.getString(R.string.toml_export_empty)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share)).assertIsNotEnabled()
    }

    @Test
    fun `export preview falls back to plain monospace text when TOML exceeds MAX_LIVE_HIGHLIGHT_CHARS`() {
        val oversizedToml =
            buildString(MAX_LIVE_HIGHLIGHT_CHARS + 512) {
                appendLine("[network_identity]")
                appendLine("network_name = \"huge-export\"")
                var i = 0
                while (length <= MAX_LIVE_HIGHLIGHT_CHARS) {
                    appendLine("# padding line $i with extra characters to exceed live highlight limit")
                    i++
                }
            }.trimEnd()
        assertTrue(oversizedToml.length > MAX_LIVE_HIGHLIGHT_CHARS)

        val oversizedPayload =
            ExportPayload(
                toml = oversizedToml,
                redactedToml = oversizedToml,
                hasSecret = false,
                fileName = "huge-export.toml",
                byteCount = oversizedToml.toByteArray(Charsets.UTF_8).size,
                lineCount = countLines(oversizedToml),
                isSingleNetwork = true,
                networkName = "huge-export",
            )

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExportPayloadBuilder provides { _, _ -> oversizedPayload },
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = listOf(SavedNetwork(id = "huge", config = NetworkConfig(networkName = "huge-export"))),
                            initialMode = TomlIoMode.Export,
                            lockMode = true,
                            onBack = {},
                            onImported = {},
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("huge-export.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        val previewNode =
            composeRule
                .onNodeWithText("network_name = \"huge-export\"", substring = true)
                .fetchSemanticsNode()
        val rendered = previewNode.config[SemanticsProperties.Text].single()
        assertEquals(oversizedToml, rendered.text)
        assertTrue("Expected no syntax highlight spans above cap", rendered.spanStyles.isEmpty())

        val expectedGutter = LineNumberGutterCache.gutterText(oversizedPayload.lineCount)
        composeRule.onNodeWithText(expectedGutter).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share)).assertIsEnabled()
        composeRule
            .onNode(hasText(context.getString(R.string.common_save)) and hasClickAction())
            .assertIsEnabled()
    }

    @Test
    fun `plain-text share catches startActivity failure, shows toast, and resets sharing state`() {
        ShadowToast.reset()
        val launchAttempts = AtomicInteger(0)
        val networks = listOf(SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "alpha-net")))

        composeRule.setContent {
            EasyTierTheme {
                val hostContext = LocalContext.current
                val failingContext =
                    remember(hostContext) {
                        object : ContextWrapper(hostContext) {
                            override fun startActivity(intent: Intent?) {
                                launchAttempts.incrementAndGet()
                                throw ActivityNotFoundException("No share target")
                            }
                        }
                    }
                CompositionLocalProvider(LocalContext provides failingContext) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = networks,
                            initialMode = TomlIoMode.Export,
                            lockMode = true,
                            onBack = {},
                            onImported = {},
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        val shareButton = composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share))
        shareButton.assertIsEnabled().performClick()
        composeRule.waitForIdle()

        val expectedToast = context.getString(R.string.toml_share_failed, "No share target")
        assertEquals(1, launchAttempts.get())
        assertEquals(expectedToast, ShadowToast.getTextOfLatestToast())

        // Verify isSharingExport was reset in finally so a subsequent tap retries cleanly.
        ShadowToast.reset()
        shareButton.assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(2, launchAttempts.get())
        assertEquals(expectedToast, ShadowToast.getTextOfLatestToast())
    }
}
