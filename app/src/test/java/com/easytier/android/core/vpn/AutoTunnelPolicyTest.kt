package com.easytier.android.core.vpn

import com.easytier.android.data.store.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(AutoTunnelDecision.StartVpn(), decision)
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
        assertEquals(AutoTunnelDecision.StartVpn(), decision)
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
        assertEquals(AutoTunnelDecision.StartVpn(), enabledDecision)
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
            AutoTunnelDecision.StartVpn(),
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
            AutoTunnelDecision.StartVpn(),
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
            AutoTunnelDecision.StartVpn(),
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
            AutoTunnelDecision.StartVpn(),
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
            AutoTunnelDecision.StartVpn(),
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

    @Test
    fun `fromAppSettings maps autoTunnelUseWildcards defaulting to false`() {
        assertFalse(AutoTunnelConfig.fromAppSettings(AppSettings()).useWildcards)
        assertTrue(AutoTunnelConfig.fromAppSettings(AppSettings(autoTunnelUseWildcards = true)).useWildcards)
    }

    @Test
    fun `wildcard matcher defaults to exact matching when useWildcards is false`() {
        val rules = setOf("Home-*", "Campus-?", "!Home-Guest", "Cafe.5G+1")
        assertTrue(isTrustedWifiSsid("Home-*", rules, useWildcards = false))
        assertFalse(isTrustedWifiSsid("Home-5G", rules, useWildcards = false))
        assertFalse(isTrustedWifiSsid("Campus-A", rules, useWildcards = false))
        assertTrue(isTrustedWifiSsid("!Home-Guest", rules, useWildcards = false))
        assertTrue(matchesTrustedWifiRule("Home-*", "Home-*", useWildcards = false))
        assertFalse(matchesTrustedWifiRule("Home-5G", "Home-*", useWildcards = false))
    }

    @Test
    fun `wildcard matcher supports star and question mark patterns`() {
        assertTrue(matchesTrustedWifiRule("Home-", "Home-*", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-5G", "Home-*", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-2.4G-Ext", "Home-*", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Office-5G", "Home-*", useWildcards = true))

        assertTrue(matchesTrustedWifiRule("Campus-A", "Campus-?", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Campus-5", "Campus-?", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Campus-", "Campus-?", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Campus-5G", "Campus-?", useWildcards = true))
    }

    @Test
    fun `wildcard matcher gives exclusion rules precedence and never trusts exclusion-only lists`() {
        val rules = setOf("Office-*", "!Office-Guest", "!Office-IoT-?")
        assertTrue(isTrustedWifiSsid("Office-5G", rules, useWildcards = true))
        assertFalse(isTrustedWifiSsid("Office-Guest", rules, useWildcards = true))
        assertFalse(isTrustedWifiSsid("Office-IoT-1", rules, useWildcards = true))
        assertTrue(isTrustedWifiSsid("Office-IoT-12", rules, useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Office-Guest", "!Office-Guest", useWildcards = true))

        // Exclusion-only list must never trust any SSID.
        val exclusionOnly = setOf("!Office-Guest", "!Cafe-*")
        assertFalse(isTrustedWifiSsid("Home-5G", exclusionOnly, useWildcards = true))
        assertFalse(isTrustedWifiSsid("Office-Guest", exclusionOnly, useWildcards = true))

        // Bare "!" rule must be ignored safely.
        assertFalse(isTrustedWifiSsid("Home-5G", setOf("!"), useWildcards = true))
        assertTrue(isTrustedWifiSsid("Home-5G", setOf("Home-*", "!"), useWildcards = true))
    }

    @Test
    fun `wildcard matcher handles escaped characters and regex metacharacters safely`() {
        assertTrue(matchesTrustedWifiRule("Lab*1", """Lab\*1""", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Lab-1", """Lab\*1""", useWildcards = true))

        assertTrue(matchesTrustedWifiRule("Net?A", """Net\?A""", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("NetXA", """Net\?A""", useWildcards = true))

        assertTrue(matchesTrustedWifiRule("!BangWifi", """\!BangWifi""", useWildcards = true))
        assertTrue(isTrustedWifiSsid("!BangWifi", setOf("""\!BangWifi"""), useWildcards = true))

        assertTrue(matchesTrustedWifiRule("""A\B""", """A\\B""", useWildcards = true))

        val literalMeta = "Cafe.WiFi+5G(Free)[1]{a}^$|end"
        assertTrue(matchesTrustedWifiRule(literalMeta, literalMeta, useWildcards = true))
        assertFalse(matchesTrustedWifiRule("CafeXWiFi+5G(Free)[1]{a}^$|end", literalMeta, useWildcards = true))
    }

    @Test
    fun `wildcard matcher handles trailing backslashes, consecutive stars, newlines, and empty patterns`() {
        // Trailing backslash matches literal backslash.
        assertTrue(matchesTrustedWifiRule("""Home\""", """Home\""", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Home", """Home\""", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("""\""", """\""", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("""A\foo""", """A\\*""", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("""A\""", """A\\*""", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("A", """A\\*""", useWildcards = true))

        // Consecutive '*' wildcards behave identically to a single '*'.
        assertTrue(matchesTrustedWifiRule("", "***", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-5G", "Home-***-5G", useWildcards = false).not())
        assertTrue(matchesTrustedWifiRule("Home--5G", "Home-***-5G", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-Mesh-5G", "Home-***-5G", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("xxayybbz", "*a**b*", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("xxayyccz", "*a**b*", useWildcards = true))

        // Newline characters are matched by '*' and '?' (matching DOT_MATCHES_ALL semantics).
        assertTrue(matchesTrustedWifiRule("Home-\n5G", "Home-*", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-\n5G", "Home-?5G", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("Home-\r\n5G", "Home-??5G", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Home-\r\n5G", "Home-?5G", useWildcards = true))

        // Empty pattern only matches empty SSID.
        assertTrue(matchesTrustedWifiRule("", "", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("Home", "", useWildcards = true))
        assertTrue(matchesTrustedWifiRule("", "*", useWildcards = true))
        assertFalse(matchesTrustedWifiRule("", "?", useWildcards = true))

        // Escaped characters in exclusion rules work without substring allocation.
        assertFalse(isTrustedWifiSsid("!Guest", setOf("*", """!\!Guest"""), useWildcards = true))
        assertFalse(isTrustedWifiSsid("Lab*1", setOf("Lab*", """!Lab\*1"""), useWildcards = true))
        assertTrue(isTrustedWifiSsid("Lab-1", setOf("Lab*", """!Lab\*1"""), useWildcards = true))

        // Single-pass scan preserves exclusion precedence regardless of rule order.
        val positiveFirst = linkedSetOf("Office-*", "!Office-Guest")
        val exclusionFirst = linkedSetOf("!Office-Guest", "Office-*")
        assertFalse(isTrustedWifiSsid("Office-Guest", positiveFirst, useWildcards = true))
        assertFalse(isTrustedWifiSsid("Office-Guest", exclusionFirst, useWildcards = true))
        assertTrue(isTrustedWifiSsid("Office-Main", positiveFirst, useWildcards = true))
        assertTrue(isTrustedWifiSsid("Office-Main", exclusionFirst, useWildcards = true))
    }

    @Test
    fun `wildcard matcher handles adversarial multi-wildcard inputs without catastrophic backtracking`() {
        val adversarialPattern = "*a".repeat(24) + "*b"
        val adversarialSsid = "a".repeat(64) + "c"
        val rules = setOf(adversarialPattern, "!$adversarialPattern")

        val startNanos = System.nanoTime()
        repeat(200) {
            assertFalse(matchesTrustedWifiRule(adversarialSsid, adversarialPattern, useWildcards = true))
            assertFalse(isTrustedWifiSsid(adversarialSsid, rules, useWildcards = true))
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue(
            "Expected linear/polynomial wildcard evaluation under 500ms, took ${elapsedMillis}ms",
            elapsedMillis < 500L,
        )
    }

    @Test
    fun `evaluateAutoTunnelDecision applies wildcard and exclusion rules when enabled`() {
        val wildcardConfig =
            enabledConfig.copy(
                trustedWifiSsids = setOf("Home-*", "!Home-Guest", "Campus-?"),
                useWildcards = true,
            )

        val trustedMatch =
            evaluateAutoTunnelDecision(
                config = wildcardConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Home-5G\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StopVpn(delaySeconds = 5), trustedMatch)

        val excludedMatch =
            evaluateAutoTunnelDecision(
                config = wildcardConfig,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Home-Guest\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StartVpn(), excludedMatch)

        // When useWildcards is false, "Home-5G" does not match "Home-*" and starts VPN.
        val exactDefault =
            evaluateAutoTunnelDecision(
                config = wildcardConfig.copy(useWildcards = false),
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Home-5G\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            )
        assertEquals(AutoTunnelDecision.StartVpn(), exactDefault)
    }

    @Test
    fun `fromAppSettings projects per-transport targets and normalized ssid mappings`() {
        val settings =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelUntrustedWifiNetworkId = "net-untrusted",
                autoTunnelMobileDataNetworkId = "net-mobile",
                autoTunnelEthernetNetworkId = "net-eth",
                wifiSsidNetworkMappings = mapOf("Office_5G" to "net-office"),
            )

        val config = AutoTunnelConfig.fromAppSettings(settings)

        assertEquals("net-untrusted", config.untrustedWifiNetworkId)
        assertEquals("net-mobile", config.mobileDataNetworkId)
        assertEquals("net-eth", config.ethernetNetworkId)
        assertEquals(mapOf("Office_5G" to "net-office"), config.wifiSsidNetworkMappings)
    }

    @Test
    fun `wifi precedence follows captive portal, no internet, location, mapped ssid, trusted, then untrusted default`() {
        val config =
            enabledConfig.copy(
                trustedWifiSsids = setOf("Home_Fiber_5G", "Studio_WiFi"),
                untrustedWifiNetworkId = "net-default-wifi",
                wifiSsidNetworkMappings =
                    mapOf(
                        "Home_Fiber_5G" to "net-mapped-override",
                        "Office_5G" to "net-office",
                    ),
            )

        // 1. Captive portal wins over mapped SSID.
        assertEquals(
            AutoTunnelDecision.StopVpn(delaySeconds = 0),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office_5G\"",
                        hasInternet = true,
                        hasValidatedInternet = false,
                        isCaptivePortal = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        // 2. No internet wins over mapped SSID.
        assertEquals(
            AutoTunnelDecision.StopVpn(delaySeconds = 5),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office_5G\"",
                        hasInternet = false,
                        hasValidatedInternet = false,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
                wasOnWifi = true,
            ),
        )

        // 3. Denied location permission skips Wi-Fi even if SSID is mapped.
        assertEquals(
            AutoTunnelDecision.Skip("wifi_ssid_unavailable"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office_5G\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = false,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        // 4. Explicit mapped SSID wins over trusted Wi-Fi rule.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-mapped-override"),
            evaluateAutoTunnelDecision(
                config = config,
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
            ),
        )

        // 5. Unmapped trusted Wi-Fi still stops running VPN with configured delay.
        assertEquals(
            AutoTunnelDecision.StopVpn(delaySeconds = 5),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Studio_WiFi\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        // 5. Mapped SSID wins over untrusted Wi-Fi default, even when connectOnUntrustedWifi is false.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-office"),
            evaluateAutoTunnelDecision(
                config = config.copy(connectOnUntrustedWifi = false),
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office_5G\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        // 6. Unmapped untrusted Wi-Fi uses untrustedWifiNetworkId default.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-default-wifi"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Cafe_Free\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )
    }

    @Test
    fun `mobile data and ethernet return configured transport target network ids`() {
        val config =
            enabledConfig.copy(
                connectOnMobileData = true,
                mobileDataNetworkId = "net-mobile",
                connectOnEthernet = true,
                ethernetNetworkId = "net-eth",
            )

        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-mobile"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-eth"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.ETHERNET,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )
    }

    @Test
    fun `running vpn switches target when resolved target differs and skips when unchanged`() {
        val config =
            enabledConfig.copy(
                wifiSsidNetworkMappings = mapOf("Office_5G" to "net-office"),
                mobileDataNetworkId = "net-mobile",
            )
        val officeWifi =
            AutoTunnelNetworkState(
                transport = NetworkTransport.WIFI,
                wifiSsid = "\"Office_5G\"",
                hasInternet = true,
                hasValidatedInternet = true,
                locationPermissionGranted = true,
            )

        // Same active target -> already_running.
        assertEquals(
            AutoTunnelDecision.Skip("already_running"),
            evaluateAutoTunnelDecision(
                config = config,
                network = officeWifi,
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
                activeTargetNetworkId = "net-office",
            ),
        )

        // Different active target -> StartVpn with new target.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-office"),
            evaluateAutoTunnelDecision(
                config = config,
                network = officeWifi,
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
                activeTargetNetworkId = "net-mobile",
            ),
        )
    }

    @Test
    fun `explicit ssid mapping takes precedence over matching wildcard trusted rule`() {
        val config =
            enabledConfig.copy(
                trustedWifiSsids = setOf("Office-*"),
                useWildcards = true,
                wifiSsidNetworkMappings = mapOf("Office-Guest" to "net-work-vpn"),
            )

        // Mapped SSID matching wildcard trusted rule starts VPN with its mapped target.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-work-vpn"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office-Guest\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = false,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )

        // Running VPN on another target switches to the mapped target instead of stopping.
        assertEquals(
            AutoTunnelDecision.StartVpn(targetNetworkId = "net-work-vpn"),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office-Guest\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
                activeTargetNetworkId = "net-other",
            ),
        )

        // Other SSIDs matching the wildcard trusted rule without a mapping still stop VPN.
        assertEquals(
            AutoTunnelDecision.StopVpn(delaySeconds = 5),
            evaluateAutoTunnelDecision(
                config = config,
                network =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Office-Corp\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    ),
                vpnRunning = true,
                isSleeping = false,
                manualOverrideActive = false,
            ),
        )
    }

    @Test
    fun `matchingTrustedWifiRule returns exact rule, wildcard rule, or null when excluded or unmatched`() {
        val rules = setOf("Office-*", "Home-5G", "!Office-Lab")

        // Wildcards disabled -> exact match only.
        assertEquals("Home-5G", matchingTrustedWifiRule("Home-5G", rules, useWildcards = false))
        assertNull(matchingTrustedWifiRule("Office-Guest", rules, useWildcards = false))

        // Wildcards enabled -> wildcard positive match returned, excluded returns null.
        assertEquals("Office-*", matchingTrustedWifiRule("Office-Guest", rules, useWildcards = true))
        assertNull(matchingTrustedWifiRule("Office-Lab", rules, useWildcards = true))
        assertNull(matchingTrustedWifiRule("Cafe-Free", rules, useWildcards = true))

        // Exact rule takes precedence over wildcard rule when both exist in set.
        assertEquals(
            "Office-Guest",
            matchingTrustedWifiRule("Office-Guest", setOf("Office-*", "Office-Guest"), useWildcards = true),
        )
    }
}
