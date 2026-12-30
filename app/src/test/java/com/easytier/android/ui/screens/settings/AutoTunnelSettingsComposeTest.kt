package com.easytier.android.ui.screens.settings

import android.Manifest
import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.vpn.AutoTunnelNetworkState
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class AutoTunnelSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `use wildcards switch toggles and reveals syntax helper hint`() {
        var currentSettings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelUseWildcards = false,
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = currentSettings,
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Home-5G",
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = { enabled ->
                        currentSettings = currentSettings.copy(autoTunnelUseWildcards = enabled)
                    },
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("auto_tunnel_wildcards_switch")
            .performScrollTo()
            .assertIsOff()
        composeRule.onNodeWithTag("auto_tunnel_wildcards_hint").assertDoesNotExist()

        composeRule.onNodeWithTag("auto_tunnel_wildcards_switch").performClick()

        composeRule.onNodeWithTag("auto_tunnel_wildcards_switch").assertIsOn()
        composeRule
            .onNodeWithTag("auto_tunnel_wildcards_hint")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Example: Home-* matches all bands. !Home-Guest excludes guest Wi-Fi.")
            .assertIsDisplayed()
    }

    @Test
    fun `wildcard rows show active match badge, exclusion subtitle, and active-first ordering`() {
        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelUseWildcards = true,
                            trustedWifiSsids = setOf("Campus-?", "!Home-Guest", "Home-*"),
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Home-5G",
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Trusted").assertIsDisplayed()
        composeRule
            .onNodeWithText("Connected now · Matches Home-5G · VPN stays off")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Excluded · VPN connects here")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("VPN stays off")
            .performScrollTo()
            .assertIsDisplayed()

        // Active matched positive rule ("Home-*") must sort above "!Home-Guest" and "Campus-?".
        val homeTop =
            composeRule
                .onNodeWithText("Home-*")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val excludedTop =
            composeRule
                .onNodeWithText("!Home-Guest")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val campusTop =
            composeRule
                .onNodeWithText("Campus-?")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected Home-* ($homeTop) above !Home-Guest ($excludedTop)", homeTop < excludedTop)
        assertTrue("Expected Home-* ($homeTop) above Campus-? ($campusTop)", homeTop < campusTop)
    }

    @Test
    fun `excluded current wifi shows untrusted badge and does not mark wildcard row connected`() {
        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelUseWildcards = true,
                            trustedWifiSsids = setOf("Home-*", "!Home-Guest"),
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Home-Guest",
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Untrusted").assertIsDisplayed()
        composeRule
            .onNodeWithText("Connected now · Matches Home-Guest · VPN stays off")
            .assertDoesNotExist()
        composeRule
            .onNodeWithText("Excluded · VPN connects here")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `add manual dialog shows wildcard hint, rejects bare exclamation mark, and accepts valid exclusion`() {
        val addedRules = mutableListOf<String>()

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelUseWildcards = true,
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = { addedRules.add(it) },
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Add manually").performScrollTo().performClick()

        composeRule
            .onNodeWithText("Use * (any text), ? (one char), ! (exclude), or \\ to escape")
            .assertIsDisplayed()

        // Bare "!" must be rejected.
        composeRule.onNodeWithText("Wi-Fi name (SSID)").performTextInput("!")
        composeRule.onNodeWithText("OK").performClick()
        composeRule.onNodeWithText("Enter a Wi-Fi name or pattern after !").assertIsDisplayed()
        assertTrue(addedRules.isEmpty())

        // Completing the exclusion rule allows confirmation.
        composeRule.onNodeWithText("Wi-Fi name (SSID)").performTextInput("Home-Guest")
        composeRule.onNodeWithText("OK").performClick()
        assertEquals(listOf("!Home-Guest"), addedRules)
    }

    @Test
    fun `wifi network mappings card shows rows, conflict warning in dialog, and saves or removes mappings`() {
        val savedMappings = mutableListOf<Pair<String, String>>()
        val removedMappings = mutableListOf<String>()
        val networks =
            listOf(
                SavedNetwork(id = "net-office", config = NetworkConfig(networkName = "Office Mesh"), enabled = true),
                SavedNetwork(id = "net-lab", config = NetworkConfig(networkName = "Lab Mesh"), enabled = true),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            trustedWifiSsids = setOf("Home_5G"),
                            wifiSsidNetworkMappings = mapOf("Office_5G" to "net-office"),
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Office_5G",
                    savedNetworks = networks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onSaveWifiMapping = { ssid, networkId -> savedMappings.add(ssid to networkId) },
                    onRemoveWifiMapping = { removedMappings.add(it) },
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Existing mapping row is rendered with target network label.
        composeRule.onNodeWithText("Wi-Fi network mappings").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Connected now · Routes to Office Mesh")
            .performScrollTo()
            .assertIsDisplayed()

        // Removing an existing mapping calls onRemoveWifiMapping.
        composeRule.onNodeWithContentDescription("Remove Office_5G").performScrollTo().performClick()
        assertEquals(listOf("Office_5G"), removedMappings)

        // Opening Add mapping dialog and typing a trusted SSID shows conflict notice and saves mapping.
        composeRule.onNodeWithText("Add mapping").performScrollTo().performClick()
        composeRule.onNodeWithText("Wi-Fi name (SSID)").performTextInput("Home_5G")
        composeRule
            .onNodeWithText("This Wi-Fi is in Trusted Wi-Fi and will be moved to mappings when saved.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Lab Mesh").performClick()
        composeRule.onNodeWithText("OK").performClick()
        assertEquals(listOf("Home_5G" to "net-lab"), savedMappings)
    }

    @Test
    fun `network triggers transport target picker updates selected network id`() {
        var selectedMobileNetworkId: String? = null
        val networks =
            listOf(
                SavedNetwork(id = "net-office", config = NetworkConfig(networkName = "Office Mesh"), enabled = true),
                SavedNetwork(id = "net-mobile", config = NetworkConfig(networkName = "Mobile Relay"), enabled = true),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelOnUntrustedWifi = true,
                            autoTunnelOnMobileData = true,
                            autoTunnelOnEthernet = false,
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    savedNetworks = networks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onSelectMobileDataNetwork = { selectedMobileNetworkId = it },
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("auto_tunnel_target_mobile_data").performScrollTo().performClick()
        composeRule.onNodeWithText("Mobile Relay").performClick()
        assertEquals("net-mobile", selectedMobileNetworkId)
    }

    @Test
    fun `mapped connected wifi shows mapped badge, target subtitle, and requires confirmation before trusting`() {
        val trustedCalls = mutableListOf<String>()
        val networks =
            listOf(
                SavedNetwork(id = "net-work", config = NetworkConfig(networkName = "WorkVPN"), enabled = true),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelUseWildcards = true,
                            trustedWifiSsids = setOf("Office-*"),
                            wifiSsidNetworkMappings = mapOf("Office-Guest" to "net-work"),
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Office-Guest",
                    savedNetworks = networks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onTrustSsid = { trustedCalls.add(it) },
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Status card shows Mapped badge and target subtitle instead of Untrusted or Trusted.
        composeRule.onNodeWithText("Mapped").assertIsDisplayed()
        composeRule.onNodeWithText("Routes to WorkVPN").assertIsDisplayed()
        composeRule.onNodeWithText("Untrusted").assertDoesNotExist()
        composeRule.onNodeWithText("Trusted").assertDoesNotExist()
        composeRule
            .onNodeWithText("Connected now · Matches Office-Guest · VPN stays off")
            .assertDoesNotExist()

        // Tapping Add to trusted opens confirmation dialog and does not trust until confirmed.
        composeRule.onNodeWithText("Add to trusted").performClick()
        composeRule.onNodeWithText("Trust this Wi-Fi instead?").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "\"Office-Guest\" is currently mapped to \"WorkVPN\". Adding it to Trusted Wi-Fi will remove that mapping and keep the VPN off on this network.",
            ).assertIsDisplayed()
        assertTrue(trustedCalls.isEmpty())

        // Canceling dismisses without trusting.
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Trust this Wi-Fi instead?").assertDoesNotExist()
        assertTrue(trustedCalls.isEmpty())

        // Confirming calls onTrustSsid with the mapped SSID.
        composeRule.onNodeWithText("Add to trusted").performClick()
        composeRule.onNodeWithText("Trust & remove mapping").performClick()
        assertEquals(listOf("Office-Guest"), trustedCalls)
    }

    @Test
    fun `wifi mapping dialog shows wildcard precedence note when wildcard trusted rule matches`() {
        val savedMappings = mutableListOf<Pair<String, String>>()
        val networks =
            listOf(
                SavedNetwork(id = "net-work", config = NetworkConfig(networkName = "WorkVPN"), enabled = true),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelUseWildcards = true,
                            trustedWifiSsids = setOf("Office-*", "!Office-Lab"),
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    savedNetworks = networks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onSaveWifiMapping = { ssid, networkId -> savedMappings.add(ssid to networkId) },
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Add mapping").performScrollTo().performClick()
        composeRule.onNodeWithText("Wi-Fi name (SSID)").performTextInput("Office-Guest")
        composeRule
            .onNodeWithText("Matches trusted wildcard rule \"Office-*\". This explicit mapping will take precedence.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        assertEquals(listOf("Office-Guest" to "net-work"), savedMappings)
    }

    @Test
    fun `master subtitle shows watching when valid target mapping exists with zero globally enabled networks`() {
        val disabledNetworks =
            listOf(
                SavedNetwork(id = "net-mobile", config = NetworkConfig(networkName = "Mobile Relay"), enabled = false),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelOnUntrustedWifi = false,
                            autoTunnelOnMobileData = true,
                            autoTunnelMobileDataNetworkId = "net-mobile",
                            autoTunnelOnEthernet = false,
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    savedNetworks = disabledNetworks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule
            .onNodeWithText("Watching Wi-Fi SSIDs and mobile data in background")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("No network selected · Auto-tunnel cannot connect")
            .assertDoesNotExist()
    }

    @Test
    fun `master subtitle shows no network when mapped target is deleted or its trigger is disabled`() {
        val disabledNetworks =
            listOf(
                SavedNetwork(id = "net-eth", config = NetworkConfig(networkName = "Ethernet Mesh"), enabled = false),
            )

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings =
                        AppSettings(
                            autoTunnelEnabled = true,
                            autoTunnelOnUntrustedWifi = false,
                            autoTunnelOnMobileData = true,
                            autoTunnelMobileDataNetworkId = "deleted-net",
                            autoTunnelOnEthernet = false,
                            autoTunnelEthernetNetworkId = "net-eth",
                        ),
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    savedNetworks = disabledNetworks,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUseWildcards = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule
            .onNodeWithText("No network selected · Auto-tunnel cannot connect")
            .assertIsDisplayed()
    }

    @Test
    fun `foreground location denial shows permanent denial fallback when LocalActivity is null`() {
        val rationaleCalls = mutableListOf<Pair<Activity, String>>()
        val registryOwner =
            fakeActivityResultRegistryOwner {
                mapOf(
                    Manifest.permission.ACCESS_FINE_LOCATION to false,
                    Manifest.permission.ACCESS_COARSE_LOCATION to false,
                )
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalActivity provides null,
                    LocalActivityResultRegistryOwner provides registryOwner,
                ) {
                    AutoTunnelSettingsScreen(
                        vm = createTestViewModel(),
                        onBack = {},
                        ioDispatcher = Dispatchers.Unconfined,
                        liveNetworkStateFlow = MutableStateFlow(null),
                        readPermissionState = { WifiLocationPermissionState.DENIED },
                        readCurrentWifiSsid = { null },
                        readCurrentNetworkState = { AutoTunnelNetworkState() },
                        shouldShowPermissionRationale = { activity, permission ->
                            rationaleCalls.add(activity to permission)
                            true
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Grant location access").performScrollTo().performClick()

        assertTrue(rationaleCalls.isEmpty())
        composeRule
            .onNodeWithText("Location permission is blocked. Enable it in app settings.")
            .assertIsDisplayed()
    }

    @Test
    fun `background location denial shows permanent denial fallback when LocalActivity is null`() {
        val rationaleCalls = mutableListOf<Pair<Activity, String>>()
        val registryOwner = fakeActivityResultRegistryOwner { false }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalActivity provides null,
                    LocalActivityResultRegistryOwner provides registryOwner,
                ) {
                    AutoTunnelSettingsScreen(
                        vm = createTestViewModel(),
                        onBack = {},
                        ioDispatcher = Dispatchers.Unconfined,
                        liveNetworkStateFlow = MutableStateFlow(null),
                        readPermissionState = { WifiLocationPermissionState.FOREGROUND_ONLY },
                        readCurrentWifiSsid = { null },
                        readCurrentNetworkState = { AutoTunnelNetworkState() },
                        shouldShowPermissionRationale = { activity, permission ->
                            rationaleCalls.add(activity to permission)
                            true
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Allow all the time").performScrollTo().performClick()

        assertTrue(rationaleCalls.isEmpty())
        composeRule
            .onNodeWithText("Location permission is blocked. Enable it in app settings.")
            .assertIsDisplayed()
    }

    @Test
    fun `foreground location denial checks rationale with LocalActivity and skips fallback when rationale is true`() {
        val hostActivity = Robolectric.buildActivity(Activity::class.java).create().get()
        val rationaleCalls = mutableListOf<Pair<Activity, String>>()
        val registryOwner =
            fakeActivityResultRegistryOwner {
                mapOf(
                    Manifest.permission.ACCESS_FINE_LOCATION to false,
                    Manifest.permission.ACCESS_COARSE_LOCATION to false,
                )
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalActivity provides hostActivity,
                    LocalActivityResultRegistryOwner provides registryOwner,
                ) {
                    AutoTunnelSettingsScreen(
                        vm = createTestViewModel(),
                        onBack = {},
                        ioDispatcher = Dispatchers.Unconfined,
                        liveNetworkStateFlow = MutableStateFlow(null),
                        readPermissionState = { WifiLocationPermissionState.DENIED },
                        readCurrentWifiSsid = { null },
                        readCurrentNetworkState = { AutoTunnelNetworkState() },
                        shouldShowPermissionRationale = { activity, permission ->
                            rationaleCalls.add(activity to permission)
                            true
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Grant location access").performScrollTo().performClick()

        assertEquals(1, rationaleCalls.size)
        assertSame(hostActivity, rationaleCalls.single().first)
        assertEquals(Manifest.permission.ACCESS_FINE_LOCATION, rationaleCalls.single().second)
        composeRule
            .onNodeWithText("Location permission is blocked. Enable it in app settings.")
            .assertDoesNotExist()
    }

    private fun createTestViewModel(): SettingsViewModel =
        SettingsViewModel(
            repoProvider = { SettingsRepository(ApplicationProvider.getApplicationContext()) },
            apkUpdaterProvider = { error("apkUpdaterProvider not used in test") },
            checkUpdateAction = { error("checkUpdateAction not used in test") },
            recordUpdateCheckAction = { _, _, _ -> },
            ioDispatcher = Dispatchers.Unconfined,
            serviceRunningProvider = { MutableStateFlow(false) },
            networksFlowProvider = { MutableStateFlow(emptyList()) },
            backupRestoreManagerProvider = { error("backupRestoreManagerProvider not used in test") },
        )

    private fun fakeActivityResultRegistryOwner(resultProvider: () -> Any?): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        @Suppress("UNCHECKED_CAST")
                        dispatchResult(requestCode, resultProvider() as O)
                    }
                }
        }
}
