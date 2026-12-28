package com.easytier.android.core.vpn

import com.easytier.android.data.store.AppSettings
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

    @Test
    fun `fromAppSettings projects idle sleep and schedule settings`() {
        val settings =
            AppSettings(
                autoTunnelEnabled = true,
                idleSleepMinutes = 15,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 22 * 60 + 30,
                sleepScheduleEndMinutes = 6 * 60 + 15,
                keepAwakeWhileCharging = false,
                keepAwakeOnWirelessDebugging = true,
            )

        val config = AutoTunnelConfig.fromAppSettings(settings)

        assertEquals(15, config.idleSleepMinutes)
        assertEquals(true, config.sleepScheduleEnabled)
        assertEquals(22 * 60 + 30, config.sleepScheduleStartMinutes)
        assertEquals(6 * 60 + 15, config.sleepScheduleEndMinutes)
        assertEquals(false, config.keepAwakeWhileCharging)
        assertEquals(true, config.keepAwakeOnWirelessDebugging)
    }

    @Test
    fun `sleeping vpn skips stop on transient network loss and missing internet`() {
        val noneDecision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network = AutoTunnelNetworkState(transport = NetworkTransport.NONE),
                vpnRunning = true,
                isSleeping = true,
                manualOverrideActive = false,
                wasOnWifi = false,
            )
        assertEquals(AutoTunnelDecision.Skip("sleeping"), noneDecision)

        val noInternetDecision =
            evaluateAutoTunnelDecision(
                config = enabledConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = false,
                        hasValidatedInternet = false,
                    ),
                vpnRunning = true,
                isSleeping = true,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.Skip("sleeping"), noInternetDecision)
    }

    @Test
    fun `sleeping vpn still stops on trusted wifi and captive portal`() {
        val trustedWifiDecision =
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
                isSleeping = true,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 5), trustedWifiDecision)

        val captivePortalDecision =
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
                isSleeping = true,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 0), captivePortalDecision)
    }

    @Test
    fun `screen off or locked defers cold start on cellular untrusted wifi and ethernet`() {
        val screenOff =
            ScreenSleepSnapshot(
                screenInteractive = false,
                userUnlocked = false,
                isCharging = false,
                isWirelessDebugging = false,
            )
        val screenOnLocked =
            ScreenSleepSnapshot(
                screenInteractive = true,
                userUnlocked = false,
                isCharging = false,
                isWirelessDebugging = false,
            )
        val config = enabledConfig.copy(connectOnEthernet = true, idleSleepMinutes = 10, sleepScheduleEnabled = false)

        val cellular =
            AutoTunnelNetworkState(
                transport = NetworkTransport.CELLULAR,
                hasInternet = true,
                hasValidatedInternet = true,
            )
        val untrustedWifi =
            AutoTunnelNetworkState(
                transport = NetworkTransport.WIFI,
                wifiSsid = "\"Airport_Free\"",
                hasInternet = true,
                hasValidatedInternet = true,
                locationPermissionGranted = true,
            )
        val ethernet =
            AutoTunnelNetworkState(
                transport = NetworkTransport.ETHERNET,
                hasInternet = true,
                hasValidatedInternet = true,
            )

        for (network in listOf(cellular, untrustedWifi, ethernet)) {
            assertEquals(
                AutoTunnelDecision.Skip("screen_off_deferred"),
                evaluateAutoTunnelDecision(
                    config = config,
                    network = network,
                    vpnRunning = false,
                    isSleeping = false,
                    manualOverrideActive = false,
                    screenSleep = screenOff,
                ),
            )
            assertEquals(
                AutoTunnelDecision.Skip("screen_off_deferred"),
                evaluateAutoTunnelDecision(
                    config = config,
                    network = network,
                    vpnRunning = false,
                    isSleeping = false,
                    manualOverrideActive = false,
                    screenSleep = screenOnLocked,
                ),
            )
        }
    }

    @Test
    fun `screen off deferral respects idleSleepMinutes keepAwake and sleep schedule window`() {
        val cellular =
            AutoTunnelNetworkState(
                transport = NetworkTransport.CELLULAR,
                hasInternet = true,
                hasValidatedInternet = true,
            )
        val screenOff =
            ScreenSleepSnapshot(
                screenInteractive = false,
                userUnlocked = false,
                isCharging = false,
                isWirelessDebugging = false,
            )

        // idleSleepMinutes == 0 -> starts normally even when screen off
        assertEquals(
            AutoTunnelDecision.StartVpn,
            evaluateAutoTunnelDecision(
                config = enabledConfig.copy(idleSleepMinutes = 0),
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep = screenOff,
            ),
        )

        // isUserEngaged == true -> starts normally
        assertEquals(
            AutoTunnelDecision.StartVpn,
            evaluateAutoTunnelDecision(
                config = enabledConfig.copy(idleSleepMinutes = 10),
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep =
                    ScreenSleepSnapshot(
                        screenInteractive = true,
                        userUnlocked = true,
                        isCharging = false,
                        isWirelessDebugging = false,
                    ),
            ),
        )

        // keepAwakeWhileCharging && isCharging -> starts normally
        assertEquals(
            AutoTunnelDecision.StartVpn,
            evaluateAutoTunnelDecision(
                config = enabledConfig.copy(idleSleepMinutes = 10, keepAwakeWhileCharging = true),
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep = screenOff.copy(isCharging = true),
            ),
        )

        // keepAwakeOnWirelessDebugging && isWirelessDebugging -> starts normally
        assertEquals(
            AutoTunnelDecision.StartVpn,
            evaluateAutoTunnelDecision(
                config =
                    enabledConfig.copy(
                        idleSleepMinutes = 10,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = true,
                    ),
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep = screenOff.copy(isWirelessDebugging = true),
            ),
        )

        // sleepScheduleEnabled: 23:00 -> 07:00
        val scheduledConfig =
            enabledConfig.copy(
                idleSleepMinutes = 10,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
            )
        // Inside schedule (02:00) -> deferred
        assertEquals(
            AutoTunnelDecision.Skip("screen_off_deferred"),
            evaluateAutoTunnelDecision(
                config = scheduledConfig,
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep = screenOff,
                minuteOfDay = 2 * 60,
            ),
        )
        // Outside schedule (12:00) -> starts normally
        assertEquals(
            AutoTunnelDecision.StartVpn,
            evaluateAutoTunnelDecision(
                config = scheduledConfig,
                network = cellular,
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
                screenSleep = screenOff,
                minuteOfDay = 12 * 60,
            ),
        )
    }
}
