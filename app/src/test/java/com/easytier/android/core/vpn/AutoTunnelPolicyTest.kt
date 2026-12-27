package com.easytier.android.core.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoTunnelPolicyTest {
    private val enabledConfig =
        AutoTunnelConfig(
            enabled = true,
            trustedWifiSsids = setOf("Home_Fiber_5G", "Studio_WiFi"),
            connectOnUntrustedWifi = true,
            connectOnMobileData = true,
            connectOnEthernet = false,
            stopOnNoInternet = true,
            pauseOnCaptivePortal = true,
            wifiStopDelaySec = 5,
        )

    @Test
    fun `normalizeWifiSsid strips quotes trims whitespace and ignores unknown sentinel`() {
        assertEquals("Home_Fiber_5G", normalizeWifiSsid("\"Home_Fiber_5G\""))
        assertEquals("Coffee Shop", normalizeWifiSsid("  \"Coffee Shop\"  "))
        assertEquals("Office-WiFi", normalizeWifiSsid("Office-WiFi"))
        assertNull(normalizeWifiSsid(null))
        assertNull(normalizeWifiSsid(""))
        assertNull(normalizeWifiSsid("   "))
        assertNull(normalizeWifiSsid("\"\""))
        assertNull(normalizeWifiSsid("<unknown ssid>"))
        assertNull(normalizeWifiSsid("\"<unknown ssid>\""))
        assertNull(normalizeWifiSsid("<UNKNOWN SSID>"))
    }

    @Test
    fun `trusted wifi stops running vpn with configured wifi stop delay`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Home_Fiber_5G\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 5), decision)
    }

    @Test
    fun `untrusted wifi starts vpn when validated internet is available`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Airport_Free\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StartVpn, decision)
    }

    @Test
    fun `denied location permission falls back to transport-only and skips wifi decisions`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Airport_Free\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = false,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.Skip("wifi_ssid_unavailable"), decision)
    }

    @Test
    fun `mobile data starts vpn even when location permission is denied`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = false,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StartVpn, decision)
    }

    @Test
    fun `ethernet respects connectOnEthernet toggle`() {
        val disabledDecision =
            evaluateAutoTunnelDecision(
                config = enabledConfig.copy(connectOnEthernet = false),
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.ETHERNET,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.Skip("ethernet_disabled"), disabledDecision)

        val enabledDecision =
            evaluateAutoTunnelDecision(
                config = enabledConfig.copy(connectOnEthernet = true),
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.ETHERNET,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StartVpn, enabledDecision)
    }

    @Test
    fun `stop on no internet applies wifi stop delay when leaving wifi`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network = AutoTunnelNetworkState(transport = NetworkTransport.NONE),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
                wasOnWifi = true,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 5), decision)
    }

    @Test
    fun `captive portal pauses running vpn immediately when enabled`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Hotel_WiFi\"",
                        hasInternet = true,
                        hasValidatedInternet = false,
                        isCaptivePortal = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 0), decision)
    }

    @Test
    fun `sleeping suppresses auto reconnect on untrusted wifi and mobile data`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    ),
                vpnRunning = false,
                isSleeping = true,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.Skip("sleeping"), decision)
    }

    @Test
    fun `other active vpn skips starting`() {
        val decision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = true,
                        hasValidatedInternet = true,
                        otherVpnActive = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.Skip("other_vpn_active"), decision)
    }
}
