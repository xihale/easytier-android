package com.easytier.android.ui.screens.toml

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TomlIoScreenClipboardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeClipboard(
        initialEntry: ClipEntry? = null,
    ) : Clipboard {
        var currentEntry: ClipEntry? = initialEntry
        var setCalls: Int = 0

        override suspend fun getClipEntry(): ClipEntry? = currentEntry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            setCalls++
            currentEntry = clipEntry
        }

        override val nativeClipboard: NativeClipboard
            get() =
                ApplicationProvider
                    .getApplicationContext<Context>()
                    .getSystemService(ClipboardManager::class.java)
    }

    private fun sampleSavedNetwork(): SavedNetwork =
        SavedNetwork(
            id = "net-1",
            config =
                NetworkConfig(
                    networkName = "office-mesh",
                    networkSecret = "secret123",
                ),
        )

    @Test
    fun `export copy writes exported TOML to LocalClipboard and shows copied toast`() {
        val fakeClipboard = FakeClipboard()
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = listOf(sampleSavedNetwork()),
                            onBack = {},
                            onImported = {},
                            initialMode = TomlIoMode.Export,
                            initialNetworkId = "net-1",
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.common_copy)).performClick()
        composeRule.waitForIdle()

        assertEquals(1, fakeClipboard.setCalls)
        val clipData = fakeClipboard.currentEntry?.clipData
        assertNotNull(clipData)
        assertTrue(clipData!!.itemCount > 0)
        val copiedText =
            clipData
                .getItemAt(0)
                .text
                ?.toString()
                .orEmpty()
        assertTrue(copiedText.contains("office-mesh"))
        assertEquals(context.getString(R.string.toml_copied_clipboard), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `import paste reads plain text from LocalClipboard into editor`() {
        val tomlText =
            """
            instance_name = "pasted-mesh"
            [network_identity]
            network_name = "pasted-mesh"
            network_secret = "s3cr3t"
            """.trimIndent()
        val fakeClipboard = FakeClipboard(ClipEntry(ClipData.newPlainText("toml", tomlText)))
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = emptyList(),
                            onBack = {},
                            onImported = {},
                            initialMode = TomlIoMode.Import,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.common_paste)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(tomlText).assertIsDisplayed()
    }

    @Test
    fun `import paste shows empty toast when clipboard entry is null or non-text`() {
        val fakeClipboard = FakeClipboard(initialEntry = null)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pasteLabel = context.getString(R.string.common_paste)
        val emptyToast = context.getString(R.string.toml_clipboard_empty)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = emptyList(),
                            onBack = {},
                            onImported = {},
                            initialMode = TomlIoMode.Import,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Null ClipEntry
        composeRule.onNodeWithText(pasteLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(emptyToast, ShadowToast.getTextOfLatestToast())

        // 2. Non-text ClipData item (text == null)
        ShadowToast.reset()
        fakeClipboard.currentEntry =
            ClipEntry(
                ClipData.newIntent("intent", Intent(Intent.ACTION_VIEW)),
            )
        composeRule.onNodeWithText(pasteLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(emptyToast, ShadowToast.getTextOfLatestToast())
    }
}
