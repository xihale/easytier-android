package com.easytier.android.ui.screens.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.data.store.AppSettings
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
class AutoTunnelSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `denied location permission shows warning banner and supports manual ssid add and remove`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = false,
                trustedWifiSsids = setOf("Home_Fiber_5G"),
                autoTunnelWifiStopDelaySec = 5,
            ),
        )
        var permissionRequested = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.DENIED,
                    currentWifiSsid = null,
                    onToggleEnabled = { settings = settings.copy(autoTunnelEnabled = it) },
                    onRequestLocationPermission = { permissionRequested++ },
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = { ssid ->
                        settings = settings.copy(trustedWifiSsids = settings.trustedWifiSsids + ssid)
                    },
                    onRemoveSsid = { ssid ->
                        settings = settings.copy(trustedWifiSsids = settings.trustedWifiSsids - ssid)
                    },
                    onToggleUntrustedWifi = { settings = settings.copy(autoTunnelOnUntrustedWifi = it) },
                    onToggleMobileData = { settings = settings.copy(autoTunnelOnMobileData = it) },
                    onToggleEthernet = { settings = settings.copy(autoTunnelOnEthernet = it) },
                    onSelectWifiStopDelay = { settings = settings.copy(autoTunnelWifiStopDelaySec = it) },
                    onToggleStopOnNoInternet = { settings = settings.copy(autoTunnelStopOnNoInternet = it) },
                    onTogglePauseOnCaptivePortal = { settings = settings.copy(autoTunnelPauseOnCaptivePortal = it) },
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Denied permission banner is displayed and triggers permission request when tapped.
        composeRule.onNodeWithText("Transport-only mode", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Grant location access").performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequested)

        // Master toggle updates enabled state.
        composeRule.onNodeWithText("Enable auto-tunneling").performClick()
        composeRule.waitForIdle()
        assertTrue(settings.autoTunnelEnabled)

        // Trusted SSID is rendered and can be removed.
        composeRule.onNodeWithText("Home_Fiber_5G").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Remove Home_Fiber_5G").performClick()
        composeRule.waitForIdle()
        assertFalse("Home_Fiber_5G" in settings.trustedWifiSsids)

        // Manual SSID dialog adds a new trusted SSID.
        composeRule.onNodeWithText("Add manually").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Studio_WiFi")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertTrue("Studio_WiFi" in settings.trustedWifiSsids)
    }

    @Test
    fun `granted location permission shows green privacy card and stop delay dialog updates value`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = true,
                trustedWifiSsids = setOf("Home_Fiber_5G"),
                autoTunnelWifiStopDelaySec = 5,
            ),
        )
        var addCurrentCalls = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Home_Fiber_5G",
                    onToggleEnabled = { settings = settings.copy(autoTunnelEnabled = it) },
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = { addCurrentCalls++ },
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = { settings = settings.copy(autoTunnelOnUntrustedWifi = it) },
                    onToggleMobileData = { settings = settings.copy(autoTunnelOnMobileData = it) },
                    onToggleEthernet = { settings = settings.copy(autoTunnelOnEthernet = it) },
                    onSelectWifiStopDelay = { settings = settings.copy(autoTunnelWifiStopDelaySec = it) },
                    onToggleStopOnNoInternet = { settings = settings.copy(autoTunnelStopOnNoInternet = it) },
                    onTogglePauseOnCaptivePortal = { settings = settings.copy(autoTunnelPauseOnCaptivePortal = it) },
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Background location granted for SSID matching").assertIsDisplayed()
        composeRule.onNodeWithText("Connected now · VPN stays off").assertIsDisplayed()

        composeRule.onNodeWithText("+ Add current Wi-Fi").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, addCurrentCalls)

        composeRule.onNodeWithText("Wi-Fi stop delay").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("10 sec").performClick()
        composeRule.waitForIdle()
        assertEquals(10, settings.autoTunnelWifiStopDelaySec)
    }
}
