package com.easytier.android.core.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AutoTunnelCoordinatorTest {
    private class FakeAutoTunnelActions(
        var vpnPermissionNeeded: Boolean = false,
    ) : AutoTunnelActions {
        var startCalls = 0
        var stopCalls = 0
        val startedTargets = mutableListOf<String?>()
        val blockedReasons = mutableListOf<AutoTunnelBlockReason>()

        override fun isVpnPermissionNeeded(): Boolean = vpnPermissionNeeded

        override suspend fun startVpn(targetNetworkId: String?): Boolean {
            startCalls++
            startedTargets.add(targetNetworkId)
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

    @Test
    fun `overlapping network and config events while startVpn is suspended invoke startVpn only once`() =
        runTest {
            val startGate = CompletableDeferred<Boolean>()
            var startCalls = 0
            val actions =
                object : AutoTunnelActions {
                    override fun isVpnPermissionNeeded(): Boolean = false

                    override suspend fun startVpn(targetNetworkId: String?): Boolean {
                        startCalls++
                        return startGate.await()
                    }

                    override suspend fun stopVpn() = Unit

                    override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) = Unit
                }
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
            assertEquals(1, startCalls)

            // Overlapping network and config events arrive while startVpn() is still suspended.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            coordinator.updateConfig(defaultConfig.copy(wifiStopDelaySec = 10))
            runCurrent()
            assertEquals(1, startCalls)

            // Completing the in-flight startVpn does not trigger a second start.
            startGate.complete(true)
            runCurrent()
            assertEquals(1, startCalls)
        }

    @Test
    fun `duplicate start is suppressed while expectedVpnRunningFromAuto is true for current transition`() =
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

            // Config update arrives before VpnController reports serviceRunning = true.
            coordinator.updateConfig(defaultConfig.copy(wifiStopDelaySec = 8))
            runCurrent()
            assertEquals(1, actions.startCalls)
        }

    @Test
    fun `unchanged network snapshot short-circuits reconcile when no captive portal debounce is active`() =
        runTest {
            var permissionChecks = 0
            val actions =
                object : AutoTunnelActions {
                    override fun isVpnPermissionNeeded(): Boolean {
                        permissionChecks++
                        return true
                    }

                    override suspend fun startVpn(targetNetworkId: String?): Boolean = false

                    override suspend fun stopVpn() = Unit

                    override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) = Unit
                }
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
            assertEquals(1, permissionChecks)

            // Identical snapshots with no active captive portal debounce short-circuit before reconcile().
            repeat(10) {
                coordinator.updateNetworkState(cellular)
            }
            runCurrent()
            assertEquals(1, permissionChecks)
        }

    @Test
    fun `serialized event loop handles concurrent updates across threads without duplicate starts`() =
        runBlocking {
            val startCalls = AtomicInteger(0)
            val startGate = CompletableDeferred<Boolean>()
            val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val actions =
                    object : AutoTunnelActions {
                        override fun isVpnPermissionNeeded(): Boolean = false

                        override suspend fun startVpn(targetNetworkId: String?): Boolean {
                            startCalls.incrementAndGet()
                            return startGate.await()
                        }

                        override suspend fun stopVpn() = Unit

                        override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) = Unit
                    }
                val coordinator = AutoTunnelCoordinator(workerScope, actions)
                coordinator.updateConfig(defaultConfig)

                val cellular =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.CELLULAR,
                        hasInternet = true,
                        hasValidatedInternet = true,
                    )
                val wifi =
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = "\"Cafe_WiFi\"",
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = true,
                    )

                val jobs =
                    List(16) { index ->
                        launch(Dispatchers.Default) {
                            repeat(10) { step ->
                                when ((index + step) % 3) {
                                    0 -> {
                                        coordinator.updateNetworkState(cellular)
                                    }

                                    1 -> {
                                        coordinator.updateNetworkState(wifi)
                                    }

                                    else -> {
                                        coordinator.updateConfig(defaultConfig.copy(wifiStopDelaySec = 5 + (step % 3)))
                                    }
                                }
                            }
                        }
                    }
                jobs.forEach { it.join() }

                // Give the serialized drain loop time to process queued events while startVpn is suspended.
                delay(100L)
                assertEquals(1, startCalls.get())

                startGate.complete(true)
                delay(50L)
                assertEquals(1, startCalls.get())
                coordinator.close()
            } finally {
                workerScope.cancel()
            }
        }

    @Test
    fun `sleeping vpn stays asleep across transient network loss and missing internet flaps`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig)
            coordinator.updateVpnState(running = true, sleeping = true)

            val cellular =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                )
            coordinator.updateNetworkState(cellular)
            runCurrent()

            // Brief drop to NONE and !hasInternet must not stop or restart a sleeping VPN.
            coordinator.updateNetworkState(AutoTunnelNetworkState(transport = NetworkTransport.NONE))
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            coordinator.updateNetworkState(cellular.copy(hasInternet = false, hasValidatedInternet = false))
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(0, actions.stopCalls)
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // Returning to cellular keeps the sleeping VPN untouched.
            coordinator.updateNetworkState(cellular)
            runCurrent()
            assertEquals(0, actions.stopCalls)
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // Moving onto trusted Wi-Fi still stops the sleeping VPN after wifiStopDelaySec.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            advanceTimeBy(5_100L)
            runCurrent()
            assertEquals(1, actions.stopCalls)
            assertFalse(coordinator.isManualOverrideActive)
        }

    @Test
    fun `screen off defers cold start until user unlocks without setting manual override`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(defaultConfig.copy(idleSleepMinutes = 10, sleepScheduleEnabled = false))
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = false,
                    userUnlocked = false,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            runCurrent()

            // Trusted Wi-Fi drops to cellular overnight while screen is off.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // Screen turns on but remains locked -> still deferred.
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = true,
                    userUnlocked = false,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // User unlocks phone -> starts VPN immediately once.
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = true,
                    userUnlocked = true,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            runCurrent()
            assertEquals(1, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            coordinator.updateVpnState(running = true, sleeping = false)
            runCurrent()
            assertEquals(1, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)
        }

    @Test
    fun `deferred screen off start wakes when keep awake charging activates`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(
                defaultConfig.copy(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = false,
                    keepAwakeWhileCharging = true,
                ),
            )
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = false,
                    userUnlocked = false,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // Plugging in charger activates keep-awake -> starts VPN once.
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = false,
                    userUnlocked = false,
                    isCharging = true,
                    isWirelessDebugging = false,
                ),
            )
            runCurrent()
            assertEquals(1, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)
        }

    @Test
    fun `deferred start during sleep schedule starts once when schedule boundary elapses`() =
        runTest {
            val utc = TimeZone.getTimeZone("UTC")
            val baseWallClockMs =
                Calendar
                    .getInstance(utc)
                    .apply {
                        set(2026, Calendar.JANUARY, 15, 6, 55, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            val actions = FakeAutoTunnelActions()
            val coordinator =
                AutoTunnelCoordinator(
                    scope = this,
                    actions = actions,
                    nowWallClockMs = { baseWallClockMs + testScheduler.currentTime },
                    timeZoneProvider = { utc },
                )
            coordinator.updateConfig(
                defaultConfig.copy(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = true,
                    sleepScheduleStartMinutes = 23 * 60,
                    sleepScheduleEndMinutes = 7 * 60,
                ),
            )
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = false,
                    userUnlocked = false,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertEquals(0, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            // 4 minutes later (06:59) -> still inside schedule.
            advanceTimeBy(4 * 60_000L)
            runCurrent()
            assertEquals(0, actions.startCalls)

            // 1 more minute (07:00) -> schedule boundary fires and starts VPN once.
            advanceTimeBy(60_000L)
            runCurrent()
            assertEquals(1, actions.startCalls)
            assertFalse(coordinator.isManualOverrideActive)

            coordinator.close()
        }

    @Test
    fun `close cancels pending schedule boundary timer`() =
        runTest {
            val utc = TimeZone.getTimeZone("UTC")
            val baseWallClockMs =
                Calendar
                    .getInstance(utc)
                    .apply {
                        set(2026, Calendar.JANUARY, 15, 6, 55, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            val actions = FakeAutoTunnelActions()
            val coordinator =
                AutoTunnelCoordinator(
                    scope = this,
                    actions = actions,
                    nowWallClockMs = { baseWallClockMs + testScheduler.currentTime },
                    timeZoneProvider = { utc },
                )
            coordinator.updateConfig(
                defaultConfig.copy(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = true,
                    sleepScheduleStartMinutes = 23 * 60,
                    sleepScheduleEndMinutes = 7 * 60,
                ),
            )
            coordinator.updateScreenSleepState(
                ScreenSleepSnapshot(
                    screenInteractive = false,
                    userUnlocked = false,
                    isCharging = false,
                    isWirelessDebugging = false,
                ),
            )
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertEquals(0, actions.startCalls)

            coordinator.close()
            advanceTimeBy(10 * 60_000L)
            runCurrent()
            assertEquals(0, actions.startCalls)
        }

    @Test
    fun `wildcard trusted wifi stops vpn and exclusion override starts vpn and notifies on other active vpn`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(
                defaultConfig.copy(
                    trustedWifiSsids = setOf("Home-*", "!Home-Guest"),
                    useWildcards = true,
                    wifiStopDelaySec = 5,
                ),
            )
            coordinator.updateVpnState(running = true, sleeping = false)

            // Wildcard-matched trusted Wi-Fi stops VPN after delay.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home-5G\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            advanceTimeBy(5_100L)
            runCurrent()
            assertEquals(1, actions.stopCalls)
            coordinator.updateVpnState(running = false, sleeping = false)
            runCurrent()

            // Other VPN active on wildcard-trusted Wi-Fi does NOT notify blocked.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home-6G\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    otherVpnActive = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            assertTrue(actions.blockedReasons.isEmpty())

            // Other VPN active on excluded Wi-Fi DOES notify blocked.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home-Guest\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    otherVpnActive = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            assertEquals(listOf(AutoTunnelBlockReason.OTHER_VPN_ACTIVE), actions.blockedReasons)

            // Clearing other VPN on excluded Wi-Fi starts VPN.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Home-Guest\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    otherVpnActive = false,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            assertEquals(1, actions.startCalls)
        }

    @Test
    fun `switching between mapped ssids and cellular target switches cleanly without latching manual override`() =
        runTest {
            val actions = FakeAutoTunnelActions()
            val coordinator = AutoTunnelCoordinator(this, actions)
            coordinator.updateConfig(
                defaultConfig.copy(
                    wifiSsidNetworkMappings =
                        mapOf(
                            "Office_5G" to "net-office",
                            "Lab_WiFi" to "net-lab",
                        ),
                    mobileDataNetworkId = "net-mobile",
                ),
            )

            // 1. Connect to Office_5G -> starts net-office.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Office_5G\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            coordinator.updateVpnState(running = true, sleeping = false)
            runCurrent()
            assertEquals(listOf("net-office"), actions.startedTargets)
            assertFalse(coordinator.isManualOverrideActive)

            // 2. Switch to Lab_WiFi while VPN is running -> switches target to net-lab.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "\"Lab_WiFi\"",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                ),
            )
            runCurrent()
            assertEquals(listOf("net-office", "net-lab"), actions.startedTargets)
            assertFalse(coordinator.isManualOverrideActive)

            // 3. Switch to cellular -> switches target to net-mobile.
            coordinator.updateNetworkState(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                ),
            )
            runCurrent()
            assertEquals(listOf("net-office", "net-lab", "net-mobile"), actions.startedTargets)
            assertFalse(coordinator.isManualOverrideActive)

            // 4. Manual stop after target switches still latches manual override.
            coordinator.updateVpnState(running = false, sleeping = false)
            runCurrent()
            assertTrue(coordinator.isManualOverrideActive)
            assertEquals(3, actions.startCalls)
        }
}
