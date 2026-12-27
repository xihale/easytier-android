package com.easytier.android.core.vpn

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoTunnelCoordinatorTest {
    private class FakeAutoTunnelActions(
        var vpnPermissionNeeded: Boolean = false,
    ) : AutoTunnelActions {
        var startCalls = 0
        var stopCalls = 0
        val blockedReasons = mutableListOf<AutoTunnelBlockReason>()

        override fun isVpnPermissionNeeded(): Boolean = vpnPermissionNeeded

        override suspend fun startVpn(): Boolean {
            startCalls++
            return true
        }

        override suspend fun stopVpn() {
            stopCalls++
        }

        override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) {
            blockedReasons.add(reason)
        }
    }

    private val defaultConfig =
        AutoTunnelConfig(
            enabled = true,
            trustedWifiSsids = setOf("Home_WiFi"),
            connectOnUntrustedWifi = true,
            connectOnMobileData = true,
            connectOnEthernet = false,
            stopOnNoInternet = true,
            pauseOnCaptivePortal = true,
            wifiStopDelaySec = 5,
        )

    @Test
    fun `wifi stop delay waits before stopping and cancels if returning to untrusted wifi`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig)
            coordinator.updateVpnState(running = true, sleeping = false)
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Cafe_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()

            // Brief disconnect from Wi-Fi schedules a 5-second stop delay.
            coordinator.updateNetworkState(AutoTunnelNetworkState(transport = NetworkTransport.NONE))
            advanceTimeBy(3_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)

            // Reconnecting to untrusted Wi-Fi before 5s cancels the pending stop.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Cafe_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)

            // Switching to trusted Wi-Fi stops VPN after the 5-second delay.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            advanceTimeBy(4_900L)
            runCurrent()
            assertEquals(0, actions.stopCalls)
            advanceTimeBy(200L)
            runCurrent()
            assertEquals(1, actions.stopCalls)
        }

    @Test
    fun `captive portal debounce ignores transient probe and pauses sustained captive portal`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions, captivePortalDebounceMs = 1_500L)
            coordinator.updateConfig(defaultConfig)
            coordinator.updateVpnState(running = true, sleeping = false)
            val hotelWifi =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Hotel_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                )
            coordinator.updateNetworkState(hotelWifi)
            runCurrent()

            // Transient captive portal clears before debounce expires -> no stop.
            coordinator.updateNetworkState(hotelWifi.copy(isCaptivePortal = true, hasValidatedInternet = false))
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)

            coordinator.updateNetworkState(hotelWifi)
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)

            // Sustained captive portal triggers pause once debounce elapses.
            coordinator.updateNetworkState(hotelWifi.copy(isCaptivePortal = true, hasValidatedInternet = false))
            advanceTimeBy(1_600L)
            runCurrent()
            assertEquals(1, actions.stopCalls)
        }

    @Test
    fun `manual override suppresses auto reconnect on same network and clears on network switch`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig)

            val cafeWifi =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Cafe_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                )
            coordinator.updateNetworkState(cafeWifi)
            runCurrent()
            assertEquals(1, actions.startCalls)

            // Auto-initiated start succeeds.
            coordinator.updateVpnState(running = true, sleeping = false)
            runCurrent()
            assertFalse(coordinator.isManualOverrideActive)

            // User manually stops VPN while still on Cafe_WiFi -> manual override latches.
            coordinator.updateVpnState(running = false, sleeping = false)
            runCurrent()
            assertTrue(coordinator.isManualOverrideActive)
            assertEquals(1, actions.startCalls)

            // Repeated network callbacks on same Cafe_WiFi do not restart VPN.
            coordinator.updateNetworkState(cafeWifi)
            runCurrent()
            assertEquals(1, actions.startCalls)

            // Switching to cellular clears manual override and auto-starts VPN.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertFalse(coordinator.isManualOverrideActive)
            assertEquals(2, actions.startCalls)
        }

    @Test
    fun `missing vpn permission or other vpn notifies only once per network transition`() =
        runTest {
            val actions = FakeAutoTunnelActions(vpnPermissionNeeded = true)
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig)

            val cellular =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                )
            coordinator.updateNetworkState(cellular)
            coordinator.updateNetworkState(cellular)
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertEquals(listOf(AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED), actions.blockedReasons)

            // Transition to another network with another VPN active notifies once for that transition.
            actions.vpnPermissionNeeded = false
            val otherVpnWifi =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Cafe_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    otherVpnActive = true,
                    locationPermissionGranted = true,
                )
            coordinator.updateNetworkState(otherVpnWifi)
            coordinator.updateNetworkState(otherVpnWifi)
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertEquals(
                listOf(
                    AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED,
                    AutoTunnelBlockReason.OTHER_VPN_ACTIVE,
                ),
                actions.blockedReasons,
            )
        }

    @Test
    fun `idle sleep transition does not latch manual override and does not reconnect while sleeping`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig)

            val cellular =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                )
            coordinator.updateNetworkState(cellular)
            runCurrent()
            assertEquals(1, actions.startCalls)
            coordinator.updateVpnState(running = true, sleeping = false)
            runCurrent()

            // ScreenSleepMonitor pauses VPN for idle sleep.
            coordinator.updateVpnState(running = false, sleeping = true)
            runCurrent()
            assertFalse(coordinator.isManualOverrideActive)
            assertEquals(1, actions.startCalls)
        }
}
