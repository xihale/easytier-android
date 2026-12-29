package com.easytier.android.ui.screens.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SettingsAutoTunnelSummaryComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val enabledNetwork =
        SavedNetwork(
            id = "settings-summary-net",
            enabled = true,
            config = NetworkConfig(networkName = "summary-net"),
        )

    private class TestLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.STARTED,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    @Test
    fun `SettingsScreen reports degraded auto-tunnel subtitle until readiness is GRANTED and refreshes on ON_RESUME`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        val netRepo = app.container.networksRepository
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val readinessRef = AtomicReference(WifiLocationPermissionState.DENIED)

        val expectedTrustedCount =
            runBlocking {
                netRepo.save(enabledNetwork)
                withTimeout(15_000L) {
                    netRepo.networks.first { list -> list.any { it.id == enabledNetwork.id && it.enabled } }
                }
                repo.setAutoTunnelEnabled(true)
                repo.setAutoTunnelOnUntrustedWifi(true)
                repo.setAutoTunnelOnMobileData(true)
                repo.addTrustedWifiSsid("Home_WiFi")
                withTimeout(15_000L) {
                    repo.settings.first { it.autoTunnelEnabled && "Home_WiFi" in it.trustedWifiSsids }
                }.trustedWifiSsids.size
            }

        try {
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        SettingsScreen(
                            readWifiReadinessState = { readinessRef.get() },
                        )
                    }
                }
            }

            // 1. DENIED shows transport-only summary even with trusted Wi-Fi configured.
            val deniedSubtitle = app.getString(R.string.settings_auto_tunnel_summary_on_transport_only)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(deniedSubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(deniedSubtitle).assertIsDisplayed()

            // 2. LOCATION_SERVICES_OFF updates on ON_RESUME.
            readinessRef.set(WifiLocationPermissionState.LOCATION_SERVICES_OFF)
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            val locationOffSubtitle = app.getString(R.string.settings_auto_tunnel_summary_on_location_off)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(locationOffSubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(locationOffSubtitle).assertIsDisplayed()

            // 3. FOREGROUND_ONLY updates on ON_RESUME.
            readinessRef.set(WifiLocationPermissionState.FOREGROUND_ONLY)
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            val fgOnlySubtitle = app.getString(R.string.settings_auto_tunnel_summary_on_fg_only)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(fgOnlySubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(fgOnlySubtitle).assertIsDisplayed()

            // 4. GRANTED updates on ON_RESUME to report active trusted Wi-Fi count.
            readinessRef.set(WifiLocationPermissionState.GRANTED)
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            val grantedSubtitle = app.getString(R.string.settings_auto_tunnel_summary_on, expectedTrustedCount)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(grantedSubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(grantedSubtitle).assertIsDisplayed()
        } finally {
            runBlocking {
                netRepo.delete(enabledNetwork.id)
                repo.setAutoTunnelEnabled(false)
                repo.removeTrustedWifiSsid("Home_WiFi")
                withTimeout(15_000L) {
                    repo.settings.first { !it.autoTunnelEnabled && "Home_WiFi" !in it.trustedWifiSsids }
                }
            }
        }
    }

    @Test
    fun `SettingsScreen reports empty-network and empty-trigger auto-tunnel summaries instead of Watching`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        val netRepo = app.container.networksRepository
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        runBlocking {
            for (net in netRepo.networks.first()) {
                netRepo.delete(net.id)
            }
            withTimeout(15_000L) {
                netRepo.networks.first { it.isEmpty() }
            }
            repo.setAutoTunnelEnabled(true)
            repo.setAutoTunnelOnUntrustedWifi(true)
            repo.setAutoTunnelOnMobileData(true)
            repo.setAutoTunnelOnEthernet(false)
            withTimeout(15_000L) {
                repo.settings.first { it.autoTunnelEnabled && it.autoTunnelOnUntrustedWifi }
            }
        }

        try {
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        SettingsScreen(
                            readWifiReadinessState = { WifiLocationPermissionState.GRANTED },
                        )
                    }
                }
            }

            // 1. Zero enabled networks -> no-network summary.
            val noNetworkSubtitle = app.getString(R.string.settings_auto_tunnel_summary_on_no_network)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(noNetworkSubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(noNetworkSubtitle).assertIsDisplayed()

            // 2. Enabled network present, all triggers disabled -> no-triggers summary.
            runBlocking {
                netRepo.save(enabledNetwork)
                repo.setAutoTunnelOnUntrustedWifi(false)
                repo.setAutoTunnelOnMobileData(false)
                repo.setAutoTunnelOnEthernet(false)
                withTimeout(15_000L) {
                    netRepo.networks.first { list -> list.any { it.enabled } }
                }
                withTimeout(15_000L) {
                    repo.settings.first {
                        !it.autoTunnelOnUntrustedWifi &&
                            !it.autoTunnelOnMobileData &&
                            !it.autoTunnelOnEthernet
                    }
                }
            }

            val noTriggersSubtitle = app.getString(R.string.settings_auto_tunnel_summary_on_no_triggers)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(noTriggersSubtitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(noTriggersSubtitle).assertIsDisplayed()
        } finally {
            runBlocking {
                netRepo.delete(enabledNetwork.id)
                repo.setAutoTunnelEnabled(false)
                repo.setAutoTunnelOnUntrustedWifi(true)
                repo.setAutoTunnelOnMobileData(true)
                repo.setAutoTunnelOnEthernet(false)
                withTimeout(15_000L) {
                    repo.settings.first { !it.autoTunnelEnabled && it.autoTunnelOnUntrustedWifi }
                }
            }
        }
    }
}
