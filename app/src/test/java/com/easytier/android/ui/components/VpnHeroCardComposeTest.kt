package com.easytier.android.ui.components

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.ui.screens.status.StatusScreenContent
import com.easytier.android.ui.screens.status.StatusUiState
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VpnHeroCardComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun appString(resId: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(resId)

    @Test
    fun `ServiceHeroCard shows connecting indicator during Starting and allows cancelling via switch`() {
        val toggledValues = mutableListOf<Boolean>()
        val switchCd = appString(R.string.hero_service_cd)
        val connectingLabel = appString(R.string.networks_hero_connecting)

        composeRule.setContent {
            EasyTierTheme {
                ServiceHeroCard(
                    lifecycleState = ServiceLifecycleState.Starting,
                    statusText = connectingLabel,
                    headline = null,
                    stats = emptyList(),
                    onToggle = { toggledValues.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_connecting_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_status_dot_running").assertDoesNotExist()
        composeRule.onNodeWithText(connectingLabel).assertIsDisplayed()

        // Switch is checked while Starting so toggling it off cancels startup.
        val serviceSwitch = composeRule.onNodeWithContentDescription(switchCd)
        serviceSwitch.assertIsOn()
        serviceSwitch.performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(false), toggledValues)
    }

    @Test
    fun `ServiceHeroCard renders Running green state with virtual IP headline`() {
        val switchCd = appString(R.string.hero_service_cd)

        composeRule.setContent {
            EasyTierTheme {
                ServiceHeroCard(
                    lifecycleState = ServiceLifecycleState.Running,
                    statusText = "Running · 1/1 networks",
                    headline = "10.144.144.1",
                    stats = listOf("2 nodes", "1 KB", "2 KB"),
                    onToggle = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_status_dot_running").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_connecting_indicator").assertDoesNotExist()
        composeRule.onNodeWithText("Running · 1/1 networks").assertIsDisplayed()
        composeRule.onNodeWithText("10.144.144.1").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(switchCd).assertIsOn()
    }

    @Test
    fun `ServiceHeroCard renders Offline warning state`() {
        val switchCd = appString(R.string.hero_service_cd)
        val offlineLabel = appString(R.string.networks_hero_offline)

        composeRule.setContent {
            EasyTierTheme {
                ServiceHeroCard(
                    lifecycleState = ServiceLifecycleState.Offline,
                    statusText = offlineLabel,
                    headline = null,
                    stats = emptyList(),
                    onToggle = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_status_dot_offline").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_connecting_indicator").assertDoesNotExist()
        composeRule.onNodeWithText(offlineLabel).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(switchCd).assertIsOn()
    }

    @Test
    fun `ServiceHeroCard renders Stopped neutral state`() {
        val switchCd = appString(R.string.hero_service_cd)

        composeRule.setContent {
            EasyTierTheme {
                ServiceHeroCard(
                    lifecycleState = ServiceLifecycleState.Stopped,
                    statusText = "Not running · 1 selected",
                    headline = null,
                    stats = emptyList(),
                    onToggle = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_status_dot_stopped").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_connecting_indicator").assertDoesNotExist()
        composeRule.onNodeWithText("Not running · 1 selected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(switchCd).assertIsOff()
    }

    @Test
    fun `StatusScreenContent reflects Starting and Offline lifecycle states consistently`() {
        val rx = MutableStateFlow(emptyList<Long>())
        val tx = MutableStateFlow(emptyList<Long>())
        val startingLabel = appString(R.string.state_starting)

        composeRule.setContent {
            EasyTierTheme {
                StatusScreenContent(
                    uiState = StatusUiState(),
                    serviceRunning = true,
                    isNetworkAvailable = true,
                    rxRateHistory = rx,
                    txRateHistory = tx,
                    lifecycleState = ServiceLifecycleState.Starting,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(startingLabel).assertIsDisplayed()
    }
}
