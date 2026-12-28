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
    fun `SettingsScreen search updates dynamically when customHosts changes`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        val dnsTitle = app.getString(R.string.settings_dns_upstream)
        val searchCd = app.getString(R.string.common_search)
        val uniqueDomain = "UniqueVaultHost.local"

        try {
            runBlocking {
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) { repo.settings.first { it.customHosts.isEmpty() } }
            }

            composeRule.setContent {
                EasyTierTheme {
                    SettingsScreen()
                }
            }

            composeRule.onNodeWithContentDescription(searchCd).performClick()
            composeRule.onNode(hasSetTextAction()).performTextInput("uniquevaulthost")
            composeRule.waitForIdle()

            // Before adding custom host, DNS setting does not match the query.
            composeRule.onNodeWithText(dnsTitle).assertDoesNotExist()

            // Adding custom host updates filteredMetas and surfaces the DNS setting item.
            runBlocking {
                repo.setCustomHosts(listOf("192.168.1.42 $uniqueDomain"))
                withTimeout(15_000) {
                    repo.settings.first { it.customHosts == listOf("192.168.1.42 $uniqueDomain") }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(dnsTitle).assertIsDisplayed()

            // Removing custom host clears the match again.
            runBlocking {
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) { repo.settings.first { it.customHosts.isEmpty() } }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isEmpty()
            }
        } finally {
            runBlocking {
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) { repo.settings.first { it.customHosts.isEmpty() } }
            }
        }
    }

    @Test
    fun `SettingsScreen search refilters when query text changes while customHosts set`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        val dnsTitle = app.getString(R.string.settings_dns_upstream)
        val searchCd = app.getString(R.string.common_search)

        try {
            runBlocking {
                repo.setCustomHosts(
                    listOf(
                        "192.168.1.42 AlphaHost.local",
                        "10.0.0.2 BetaHost.local",
                    ),
                )
                withTimeout(15_000) { repo.settings.first { it.customHosts.size == 2 } }
            }

            composeRule.setContent {
                EasyTierTheme {
                    SettingsScreen()
                }
            }

            composeRule.onNodeWithContentDescription(searchCd).performClick()
            composeRule.onNode(hasSetTextAction()).performTextInput("alphahost")
            composeRule.waitForIdle()
            composeRule.onNodeWithText(dnsTitle).assertIsDisplayed()

            // Replacing the query re-filters against the live customHosts list.
            composeRule.onNode(hasSetTextAction()).performTextReplacement("betahost")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(dnsTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(dnsTitle).assertIsDisplayed()
        } finally {
            runBlocking {
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) { repo.settings.first { it.customHosts.isEmpty() } }
            }
        }
    }
}
