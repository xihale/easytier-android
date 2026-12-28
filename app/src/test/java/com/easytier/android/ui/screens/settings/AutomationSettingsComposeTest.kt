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
import androidx.compose.ui.test.performScrollTo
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
    fun `automation settings screen toggles opt-in and copies package, permission, actions, and extras`() {
        val clipboard = FakeClipboard()
        var enabled by mutableStateOf(false)
        val packageName = "com.easytier.android.native"
        val expectedPermission = AutomationContract.controlVpnPermission(packageName)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    AutomationSettingsContent(
                        allowAutomationIntents = enabled,
                        packageName = packageName,
                        onToggleAutomation = { enabled = it },
                        onBack = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("External automation").assertIsDisplayed()
        composeRule.onNodeWithText("Allow external automation").assertIsDisplayed()
        composeRule.onNodeWithText(expectedPermission, substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithText("blocks all external automation requests", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("trampoline", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("broadcast receiver", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("Target package").assertIsDisplayed()
        composeRule.onNodeWithText("Package name").assertIsDisplayed()
        composeRule.onNodeWithText(packageName).assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_CONNECT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_DISCONNECT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_TOGGLE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Use exit node").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(AutomationContract.ACTION_USE_EXIT_NODE).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Unsupported when manual routes are enabled", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Optional extras").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Target network").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Exit node").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("exit_node (IPv4 address)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Allow LAN access").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("allow_lan_access (true / false)").performScrollTo().assertIsDisplayed()

        // Toggle switch on
        assertFalse(enabled)
        composeRule.onNodeWithText("Allow external automation").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(enabled)

        // Copy full runtime permission
        composeRule.onNodeWithContentDescription("Copy permission name").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(expectedPermission, clipboard.lastCopied)

        // Copy Target package name
        composeRule.onNodeWithContentDescription("Copy Package name").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(packageName, clipboard.lastCopied)

        // Copy Connect
        composeRule.onNodeWithContentDescription("Copy Connect").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_CONNECT, clipboard.lastCopied)

        // Copy Disconnect
        composeRule.onNodeWithContentDescription("Copy Disconnect").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_DISCONNECT, clipboard.lastCopied)

        // Copy Toggle
        composeRule.onNodeWithContentDescription("Copy Toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_TOGGLE, clipboard.lastCopied)

        // Copy Use exit node
        composeRule.onNodeWithContentDescription("Copy Use exit node").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.ACTION_USE_EXIT_NODE, clipboard.lastCopied)

        // Copy Target network extra key
        composeRule.onNodeWithContentDescription("Copy Target network").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.EXTRA_NETWORK, clipboard.lastCopied)
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()

        // Copy Exit node extra key
        composeRule.onNodeWithContentDescription("Copy Exit node").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.EXTRA_EXIT_NODE, clipboard.lastCopied)
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()

        // Copy Allow LAN access extra key
        composeRule.onNodeWithContentDescription("Copy Allow LAN access").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, clipboard.lastCopied)
    }

    @Test
    fun `automation settings screen displays and copies custom debug package name and permission`() {
        val clipboard = FakeClipboard()
        val debugPackageName = "com.easytier.android.native.debug"
        val expectedPermission = "com.easytier.android.native.debug.permission.CONTROL_VPN"

        assertEquals(expectedPermission, AutomationContract.controlVpnPermission(debugPackageName))

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    AutomationSettingsContent(
                        allowAutomationIntents = true,
                        packageName = debugPackageName,
                        onToggleAutomation = {},
                        onBack = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText(debugPackageName).assertIsDisplayed()
        composeRule.onNodeWithText(expectedPermission, substring = true).assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Copy permission name").performClick()
        composeRule.waitForIdle()
        assertEquals(expectedPermission, clipboard.lastCopied)

        composeRule.onNodeWithContentDescription("Copy Package name").performClick()
        composeRule.waitForIdle()
        assertEquals(debugPackageName, clipboard.lastCopied)
    }

    @Test
    fun `settings search finds External automation for automation intent Tasker and MacroDroid`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val haystacks = buildAppSettingHaystacks(context.resources)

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
