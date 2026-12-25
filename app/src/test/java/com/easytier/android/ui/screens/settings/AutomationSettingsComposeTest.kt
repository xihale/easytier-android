package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.vpn.AutomationContract
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class AutomationSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeClipboard : Clipboard {
        var lastCopied: String? = null

        override suspend fun getClipEntry(): ClipEntry? = null

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            lastCopied =
                clipEntry
                    ?.clipData
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
        }

        override val nativeClipboard: NativeClipboard
            get() = error("nativeClipboard not used in test")
    }

    @Test
    fun `automation settings screen toggles opt-in and copies each intent action and network extra`() {
        val clipboard = FakeClipboard()
        var enabled by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    AutomationSettingsContent(
                        allowAutomationIntents = enabled,
                        onToggleAutomation = { enabled = it },
                        onBack = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("External automation").assertIsDisplayed()
        composeRule.onNodeWithText("Allow external automation").assertIsDisplayed()
        composeRule.onNodeWithText("CONTROL_VPN", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_CONNECT).assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_DISCONNECT).assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithText("Target network").assertIsDisplayed()

        // Toggle switch on
        assertFalse(enabled)
        composeRule.onNodeWithText("Allow external automation").performClick()
        composeRule.waitForIdle()
        assertTrue(enabled)

        // Copy Connect
        composeRule.onNodeWithContentDescription("Copy Connect").performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_CONNECT, clipboard.lastCopied)

        // Copy Disconnect
        composeRule.onNodeWithContentDescription("Copy Disconnect").performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_DISCONNECT, clipboard.lastCopied)

        // Copy Toggle
        composeRule.onNodeWithContentDescription("Copy Toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_TOGGLE, clipboard.lastCopied)

        // Copy Target network extra key
        composeRule.onNodeWithContentDescription("Copy Target network").performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.EXTRA_NETWORK, clipboard.lastCopied)
    }

    @Test
    fun `settings search finds External automation for automation intent Tasker and MacroDroid`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val haystacks = buildAppSettingHaystacks(context)

        for (query in listOf("automation", "intent", "Tasker", "MacroDroid")) {
            val matches =
                filterAppSettings(
                    query = query,
                    enableSocks5 = false,
                    staticHaystacks = haystacks,
                )
            assertTrue(
                "Expected ExternalAutomation to match search query '$query'",
                matches.any { it.id == AppSettingId.ExternalAutomation },
            )
        }
    }
}
