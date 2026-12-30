package com.easytier.android.core.vpn

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoTunnelServicePipelineTest {
    private class CountingAutoTunnelActions : AutoTunnelActions {
        var permissionChecks = 0
        var startCalls = 0
        var stopCalls = 0

        override fun isVpnPermissionNeeded(): Boolean {
            permissionChecks++
            return false
        }

        override suspend fun startVpn(targetNetworkId: String?): Boolean {
            startCalls++
            return true
        }

        override suspend fun stopVpn() {
            stopCalls++
        }

        override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) = Unit
    }

    @Test
    fun `burst of 20 identical capability callbacks with null ssid triggers at most one fallback read and one reconcile`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val actions = CountingAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(
                AutoTunnelConfig(
                    enabled = true,
                    trustedWifiSsids = setOf("Home_WiFi"),
                    connectOnUntrustedWifi = true,
                ),
            )
            runCurrent()

            var fallbackReads = 0
            val snapshots = mutableListOf<AutoTunnelNetworkState>()
            val pipeline =
                AutoTunnelNetworkPipeline(
                    scope = this,
                    ioDispatcher = ioDispatcher,
                    ssidFallbackCoalesceMs = 100L,
                    readLocationPermissionState = { WifiLocationPermissionState.GRANTED },
                    isOwnTunEstablished = { false },
                    readFallbackWifiSsid = {
                        fallbackReads++
                        "Cafe_WiFi"
                    },
                    onSnapshot = { snapshot ->
                        snapshots.add(snapshot)
                        coordinator.updateNetworkState(snapshot)
                    },
                )
            pipeline.start()

            val summary =
                PhysicalNetworkSummary(
                    transport = NetworkTransport.WIFI,
                    hasInternet = true,
                    hasValidatedInternet = true,
                    isCaptivePortal = false,
                    capabilitiesSsid = null,
                )
            val networkKey = "wifi-1"
            assertTrue(pipeline.onPhysicalCapabilitiesChanged(networkKey, summary))
            repeat(19) {
                assertFalse(pipeline.onPhysicalCapabilitiesChanged(networkKey, summary))
            }

            advanceTimeBy(150L)
            runCurrent()

            assertEquals(1, fallbackReads)
            assertEquals(1, snapshots.size)
            assertEquals("Cafe_WiFi", snapshots.single().wifiSsid)
            assertEquals(1, actions.permissionChecks)
            assertEquals(1, actions.startCalls)

            pipeline.close()
            coordinator.close()
        }

    @Test
    fun `rapid burst of changing wifi capabilities with null ssid coalesces fallback reads`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            var fallbackReads = 0
            val snapshots = mutableListOf<AutoTunnelNetworkState>()
            val pipeline =
                AutoTunnelNetworkPipeline(
                    scope = this,
                    ioDispatcher = ioDispatcher,
                    ssidFallbackCoalesceMs = 100L,
                    readLocationPermissionState = { WifiLocationPermissionState.GRANTED },
                    isOwnTunEstablished = { false },
                    readFallbackWifiSsid = {
                        fallbackReads++
                        "Airport_Free"
                    },
                    onSnapshot = { snapshots.add(it) },
                )
            pipeline.start()

            val networkKey = "wifi-1"
            pipeline.onPhysicalCapabilitiesChanged(
                networkKey,
                PhysicalNetworkSummary(
                    transport = NetworkTransport.WIFI,
                    hasInternet = true,
                    hasValidatedInternet = false,
                    isCaptivePortal = false,
                    capabilitiesSsid = null,
                ),
            )
            runCurrent()
            advanceTimeBy(40L)
            pipeline.onPhysicalCapabilitiesChanged(
                networkKey,
                PhysicalNetworkSummary(
                    transport = NetworkTransport.WIFI,
                    hasInternet = true,
                    hasValidatedInternet = true,
                    isCaptivePortal = false,
                    capabilitiesSsid = null,
                ),
            )
            advanceTimeBy(100L)
            runCurrent()

            assertEquals(1, fallbackReads)
            assertEquals(1, snapshots.size)
            assertTrue(snapshots.single().hasValidatedInternet)
            assertEquals("Airport_Free", snapshots.single().wifiSsid)

            pipeline.close()
        }

    @Test
    fun `pipeline evaluates permission state once per pass and forwards readiness to callback`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            var currentState = WifiLocationPermissionState.LOCATION_SERVICES_OFF
            var permissionChecks = 0
            val evaluatedStates = mutableListOf<WifiLocationPermissionState>()
            val snapshots = mutableListOf<AutoTunnelNetworkState>()
            val pipeline =
                AutoTunnelNetworkPipeline(
                    scope = this,
                    ioDispatcher = ioDispatcher,
                    ssidFallbackCoalesceMs = 0L,
                    readLocationPermissionState = {
                        permissionChecks++
                        currentState
                    },
                    isOwnTunEstablished = { false },
                    readFallbackWifiSsid = { null },
                    onLocationPermissionEvaluated = { evaluatedStates.add(it) },
                    onSnapshot = { snapshots.add(it) },
                )
            pipeline.start()

            val expectedOrder =
                listOf(
                    WifiLocationPermissionState.LOCATION_SERVICES_OFF,
                    WifiLocationPermissionState.FOREGROUND_ONLY,
                    WifiLocationPermissionState.DENIED,
                    WifiLocationPermissionState.GRANTED,
                )
            for (state in expectedOrder) {
                currentState = state
                pipeline.requestRefresh()
                runCurrent()
            }

            assertEquals(expectedOrder.size, permissionChecks)
            assertEquals(expectedOrder, evaluatedStates)
            assertEquals(
                expectedOrder.map { it.isReady },
                snapshots.map { it.locationPermissionGranted },
            )

            pipeline.close()
        }

    @Test
    fun `unrelated AppSettings writes emit zero distinct AutoTunnelConfig updates`() =
        runTest {
            val settingsFlow =
                MutableStateFlow(
                    AppSettings(
                        autoTunnelEnabled = true,
                        trustedWifiSsids = setOf("Home_WiFi"),
                        themeMode = "system",
                        pinnedPeers = emptySet(),
                    ),
                )
            val receivedConfigs = mutableListOf<AutoTunnelConfig>()
            val job =
                launch {
                    settingsFlow
                        .map { AutoTunnelConfig.fromAppSettings(it) }
                        .distinctUntilChanged()
                        .collect { receivedConfigs.add(it) }
                }
            runCurrent()
            assertEquals(1, receivedConfigs.size)

            // Unrelated preference writes must not re-emit AutoTunnelConfig.
            settingsFlow.value = settingsFlow.value.copy(themeMode = "dark")
            settingsFlow.value = settingsFlow.value.copy(pinnedPeers = setOf("peer-1"))
            settingsFlow.value = settingsFlow.value.copy(lastUpdateCheckAt = 123456L)
            runCurrent()
            assertEquals(1, receivedConfigs.size)

            // An actual auto-tunnel setting change emits once.
            settingsFlow.value = settingsFlow.value.copy(trustedWifiSsids = setOf("Home_WiFi", "Office_WiFi"))
            runCurrent()
            assertEquals(2, receivedConfigs.size)
            assertEquals(setOf("Home_WiFi", "Office_WiFi"), receivedConfigs.last().trustedWifiSsids)

            job.cancel()
        }

    @Test
    fun `foreground notification text cache skips identical text and updates when text changes`() {
        val cache = ForegroundNotificationTextCache()

        // Initial onStartCommand always enters foreground.
        assertTrue(cache.shouldUpdate("Watching networks", force = true))
        // Repeated non-forced update with identical text is skipped.
        assertFalse(cache.shouldUpdate("Watching networks"))
        // Permission revocation changes text -> updates once.
        assertTrue(cache.shouldUpdate("Transport-only mode"))
        assertFalse(cache.shouldUpdate("Transport-only mode"))
        // Forced update in onStartCommand always passes through.
        assertTrue(cache.shouldUpdate("Transport-only mode", force = true))
    }

    @Test
    fun `watchingNotificationTextRes maps every readiness state to distinct accurate copy`() {
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_watching,
            watchingNotificationTextRes(WifiLocationPermissionState.GRANTED),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_location_off,
            watchingNotificationTextRes(WifiLocationPermissionState.LOCATION_SERVICES_OFF),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_foreground_only,
            watchingNotificationTextRes(WifiLocationPermissionState.FOREGROUND_ONLY),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_transport_only,
            watchingNotificationTextRes(WifiLocationPermissionState.DENIED),
        )
    }

    @Test
    fun `watchingNotificationTextRes maps unified AutoTunnelReadiness states including empty config blockers`() {
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_watching,
            watchingNotificationTextRes(AutoTunnelReadiness.WATCHING),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_location_off,
            watchingNotificationTextRes(AutoTunnelReadiness.LOCATION_SERVICES_OFF),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_foreground_only,
            watchingNotificationTextRes(AutoTunnelReadiness.FOREGROUND_ONLY),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_transport_only,
            watchingNotificationTextRes(AutoTunnelReadiness.DENIED),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_no_network,
            watchingNotificationTextRes(AutoTunnelReadiness.NO_ENABLED_NETWORK),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_no_triggers,
            watchingNotificationTextRes(AutoTunnelReadiness.NO_TRIGGERS_ENABLED),
        )
        assertEquals(
            com.easytier.android.R.string.auto_tunnel_notification_stopping,
            watchingNotificationTextRes(AutoTunnelReadiness.OFF),
        )
    }

    @Test
    fun `pipeline publishes live AutoTunnelNetworkState snapshots and resets to null on stop`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            AutoTunnelService.publishLiveNetworkState(null)
            assertNull(AutoTunnelService.liveNetworkState.value)

            val pipeline =
                AutoTunnelNetworkPipeline(
                    scope = this,
                    ioDispatcher = ioDispatcher,
                    ssidFallbackCoalesceMs = 0L,
                    readLocationPermissionState = { WifiLocationPermissionState.GRANTED },
                    isOwnTunEstablished = { false },
                    readFallbackWifiSsid = { "Cafe_Guest_5G" },
                    onSnapshot = { snapshot ->
                        AutoTunnelService.publishLiveNetworkState(snapshot)
                    },
                )
            try {
                pipeline.start()
                pipeline.onPhysicalCapabilitiesChanged(
                    "wifi-1",
                    PhysicalNetworkSummary(
                        transport = NetworkTransport.WIFI,
                        hasInternet = true,
                        hasValidatedInternet = true,
                        isCaptivePortal = false,
                        capabilitiesSsid = "Cafe_Guest_5G",
                    ),
                )
                runCurrent()

                val published = AutoTunnelService.liveNetworkState.value
                assertEquals(NetworkTransport.WIFI, published?.transport)
                assertEquals("Cafe_Guest_5G", published?.normalizedSsid)
                assertTrue(published?.hasValidatedInternet == true)

                pipeline.onPhysicalNetworkLost("wifi-1")
                runCurrent()
                assertEquals(NetworkTransport.NONE, AutoTunnelService.liveNetworkState.value?.transport)

                pipeline.close()
                AutoTunnelService.publishLiveNetworkState(null)
                assertNull(AutoTunnelService.liveNetworkState.value)
            } finally {
                pipeline.close()
                AutoTunnelService.publishLiveNetworkState(null)
            }
        }

    @Test
    fun `resolveAutoTunnelTargetNetworks selects exact target, handles disabled target, and falls back when deleted`() {
        val office = SavedNetwork(id = "net-office", config = NetworkConfig(networkName = "Office"), enabled = true)
        val home = SavedNetwork(id = "net-home", config = NetworkConfig(networkName = "Home"), enabled = true)
        val labDisabled = SavedNetwork(id = "net-lab", config = NetworkConfig(networkName = "Lab"), enabled = false)
        val all = listOf(office, home, labDisabled)

        // Null target -> all enabled networks.
        assertEquals(listOf(office, home), resolveAutoTunnelTargetNetworks(all, targetNetworkId = null))

        // Exact target match -> only that network (even if globally disabled).
        assertEquals(listOf(office), resolveAutoTunnelTargetNetworks(all, targetNetworkId = "net-office"))
        assertEquals(listOf(labDisabled), resolveAutoTunnelTargetNetworks(all, targetNetworkId = "net-lab"))

        // Missing/deleted target ID -> safe fallback to all enabled networks.
        assertEquals(listOf(office, home), resolveAutoTunnelTargetNetworks(all, targetNetworkId = "net-deleted"))
    }
}
