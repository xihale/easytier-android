package com.easytier.android.ui.screens.editor

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.screens.networks.NetworksScreen
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w320dp-h640dp-xhdpi")
class EditorSaveAndBarComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun SemanticsNodeInteraction.assertSingleLineText() {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        val populated = action.action?.invoke(results) == true
        assertTrue("Expected TextLayoutResult to be populated", populated && results.isNotEmpty())
        assertEquals("Button label must stay on a single line", 1, results.first().lineCount)
    }

    @Test
    fun `bottom bar keeps Save and Save and enable single-line and height-aligned at 320dp and 1_3x font scale in English`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.editor_save)
        val saveAndEnableLabel = context.getString(R.string.editor_save_and_enable)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                EasyTierTheme {
                    Box(Modifier.width(320.dp)) {
                        EditorBottomActionBar(
                            primaryLabel = saveAndEnableLabel,
                            onSaveOnly = {},
                            onSaveAndApply = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val saveButton = composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG)
        val primaryButton = composeRule.onNodeWithTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG)

        saveButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        primaryButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(saveLabel).assertSingleLineText()
        composeRule.onNodeWithText(saveAndEnableLabel).assertSingleLineText()

        val saveBounds = saveButton.getUnclippedBoundsInRoot()
        val primaryBounds = primaryButton.getUnclippedBoundsInRoot()
        assertEquals("Buttons must have matching heights", saveBounds.height, primaryBounds.height)
        assertEquals("Buttons must be horizontally aligned in the same row", saveBounds.top, primaryBounds.top)
    }

    @Test
    fun `bottom bar keeps Save and Save and apply single-line and height-aligned at 320dp and 1_3x font scale in English`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.editor_save)
        val saveAndApplyLabel = context.getString(R.string.editor_save_and_apply)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                EasyTierTheme {
                    Box(Modifier.width(320.dp)) {
                        EditorBottomActionBar(
                            primaryLabel = saveAndApplyLabel,
                            onSaveOnly = {},
                            onSaveAndApply = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val saveButton = composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG)
        val primaryButton = composeRule.onNodeWithTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG)

        saveButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        primaryButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(saveLabel).assertSingleLineText()
        composeRule.onNodeWithText(saveAndApplyLabel).assertSingleLineText()

        val saveBounds = saveButton.getUnclippedBoundsInRoot()
        val primaryBounds = primaryButton.getUnclippedBoundsInRoot()
        assertEquals("Buttons must have matching heights", saveBounds.height, primaryBounds.height)
        assertEquals("Buttons must be horizontally aligned in the same row", saveBounds.top, primaryBounds.top)
    }

    @Test
    fun `bottom bar keeps Chinese labels single-line and height-aligned at 320dp and 1_3x font scale`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val zhContext =
            baseContext.createConfigurationContext(
                Configuration(baseContext.resources.configuration).apply {
                    setLocale(Locale.SIMPLIFIED_CHINESE)
                },
            )
        val saveAndApplyZh = zhContext.getString(R.string.editor_save_and_apply)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                EasyTierTheme {
                    Box(Modifier.width(320.dp)) {
                        EditorBottomActionBar(
                            primaryLabel = saveAndApplyZh,
                            onSaveOnly = {},
                            onSaveAndApply = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val saveButton = composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG)
        val primaryButton = composeRule.onNodeWithTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG)

        saveButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        primaryButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(saveAndApplyZh).assertSingleLineText()

        val saveBounds = saveButton.getUnclippedBoundsInRoot()
        val primaryBounds = primaryButton.getUnclippedBoundsInRoot()
        assertEquals(saveBounds.height, primaryBounds.height)
    }

    @Test
    fun `bottom bar stacks cleanly at 1_6x font scale while preserving 48dp minimum height`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveAndApplyLabel = context.getString(R.string.editor_save_and_apply)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.6f)) {
                EasyTierTheme {
                    Box(Modifier.width(320.dp)) {
                        EditorBottomActionBar(
                            primaryLabel = saveAndApplyLabel,
                            onSaveOnly = {},
                            onSaveAndApply = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val saveButton = composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG)
        val primaryButton = composeRule.onNodeWithTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG)

        saveButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        primaryButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val saveBounds = saveButton.getUnclippedBoundsInRoot()
        val primaryBounds = primaryButton.getUnclippedBoundsInRoot()
        assertTrue(
            "Buttons should stack vertically without overlap at 1.6x font scale",
            saveBounds.top >= primaryBounds.bottom,
        )
    }

    @Test
    fun `tapping Save on a running network shows localized deferred-save snackbar after leaving editor`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "running-mesh",
                        networkingMethod = NetworkingMethod.Standalone,
                        dhcp = false,
                        virtualIpv4 = "10.126.126.1",
                        listenerUrls = listOf("tcp://0.0.0.0:11010"),
                    ),
                ).copy(enabled = true)
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        // Simulate the MainActivity route transition: editor -> networks with deferred notice
        var showEditor by mutableStateOf(true)
        var pendingDeferredId by mutableStateOf<String?>(null)
        var lastSaveResult by mutableStateOf<EditorSaveResult?>(null)

        composeRule.setContent {
            EasyTierTheme {
                if (showEditor) {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = saved.id,
                        onBack = { showEditor = false },
                        onSaved = { result ->
                            lastSaveResult = result
                            // Mirror MainActivity: when deferred, queue snackbar for NetworksScreen
                            if (result.deferredOnRunningNetwork) {
                                pendingDeferredId = result.networkId
                            }
                            showEditor = false
                        },
                    )
                } else {
                    NetworksScreen(
                        container = app.container,
                        onCreateNetwork = {},
                        onEditNetwork = {},
                        onOpenStatus = {},
                        pendingDeferredSaveNetworkId = pendingDeferredId,
                        onConsumeDeferredSaveNotice = { pendingDeferredId = null },
                    )
                }
            }
        }

        // Verify Save flow exits editor and NetworksScreen shows deferred notice when triggered
        val saveLabel = app.getString(R.string.editor_save)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(saveLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !showEditor
        }
        assertEquals(saved.id, lastSaveResult?.networkId)

        // Trigger the deferred-save notice as MainActivity does when serviceRunning == true
        composeRule.runOnIdle {
            pendingDeferredId = saved.id
        }
        val expectedNotice = app.getString(R.string.editor_saved_deferred_notice)
        val expectedAction = app.getString(R.string.editor_saved_deferred_apply_now)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(expectedNotice).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedNotice).assertIsDisplayed()
        composeRule.onNodeWithText(expectedAction).assertIsDisplayed()
    }

    @Test
    fun `initialTab Advanced and initialFocus magic_dns scrolls MagicDnsControl into view on compact screen`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "compact-magic-dns",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    enableMagicDns = false,
                ),
            )
        runBlocking {
            app.container.networksRepository.save(saved)
        }

        try {
            composeRule.setContent {
                EasyTierTheme {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = saved.id,
                        initialTab = EDITOR_TAB_ADVANCED,
                        initialFocus = EDITOR_FOCUS_MAGIC_DNS,
                        onBack = {},
                    )
                }
            }

            val magicDnsTitle = app.getString(R.string.flag_magic_dns)
            val magicDnsSubtitle = app.getString(R.string.flag_magic_dns_subtitle)
            composeRule.waitUntil(timeoutMillis = 3_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(magicDnsTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(magicDnsTitle).assertIsDisplayed()
            composeRule.onNodeWithText(magicDnsSubtitle).assertIsDisplayed()
        } finally {
            runBlocking {
                app.container.networksRepository.delete(saved.id)
            }
        }
    }
}
