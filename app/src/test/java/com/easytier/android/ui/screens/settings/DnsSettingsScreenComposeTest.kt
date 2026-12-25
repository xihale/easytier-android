package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.DnsServers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class DnsSettingsScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `reset button is disabled on defaults and enabled when modified reordered or empty`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resetLabel = context.getString(R.string.dns_reset_default)
        val resetDoneMessage = context.getString(R.string.dns_reset_done)
        var servers by mutableStateOf(DnsServers.DEFAULT_SERVERS)
        var resetCalls = 0

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = servers,
                    onSetDnsServers = { servers = it },
                    onResetDnsServers = {
                        resetCalls++
                        servers = DnsServers.DEFAULT_SERVERS
                    },
                    onBack = {},
                )
            }
        }

        // Default encrypted DoT servers: reset is disabled
        composeRule.onNodeWithText(resetLabel).assertIsNotEnabled()

        // Reordered default servers: reset is enabled
        servers = DnsServers.DEFAULT_SERVERS.reversed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(resetLabel).assertIsEnabled()

        // Empty list (plain UDP fallback): reset is enabled
        servers = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(resetLabel).assertIsEnabled()

        // Tapping reset restores defaults, disables reset, and shows confirmation snackbar
        composeRule.onNodeWithText(resetLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, resetCalls)
        assertEquals(DnsServers.DEFAULT_SERVERS, servers)
        composeRule.onNodeWithText(resetLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(resetDoneMessage).assertIsDisplayed()
    }
}
