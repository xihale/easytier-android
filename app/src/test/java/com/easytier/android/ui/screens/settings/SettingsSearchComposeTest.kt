package com.easytier.android.ui.screens.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SettingsSearchComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SettingsScreen search updates when customHosts changes`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        val searchCd = app.getString(R.string.common_search)
        val dnsTitle = app.getString(R.string.dns_title)

        try {
            runBlocking {
                repo.setCustomHosts(listOf("192.168.1.10 AlphaHost.local"))
                withTimeout(15_000) {
                    repo.settings.first { it.customHosts == listOf("192.168.1.10 AlphaHost.local") }
                }
            }

            composeRule.setContent {
                EasyTierTheme {
                    SettingsScreen()
                }
            }

            composeRule.onNodeWithContentDescription(searchCd).performClick()
            composeRule.onNode(hasSetTextAction()).performTextInput("alphahost")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(dnsTitle).assertIsDisplayed()

            // Update customHosts while search is active; search results must react to the updated list.
            runBlocking {
                repo.setCustomHosts(listOf("10.0.0.2 BetaHost.local"))
                withTimeout(15_000) {
                    repo.settings.first { it.customHosts == listOf("10.0.0.2 BetaHost.local") }
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isEmpty()
            }

            composeRule.onNode(hasSetTextAction()).performTextReplacement("betahost")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(dnsTitle).assertIsDisplayed()
        } finally {
            runBlocking {
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) {
                    repo.settings.first { it.customHosts.isEmpty() }
                }
            }
        }
    }
}
