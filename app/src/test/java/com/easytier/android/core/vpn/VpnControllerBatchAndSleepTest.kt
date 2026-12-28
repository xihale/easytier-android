package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksSource
import com.easytier.android.data.store.SettingsSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Collections
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VpnControllerBatchAndSleepTest {
    private class FakeSettingsSource(
        initial: AppSettings,
    ) : SettingsSource {
        val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state

        override suspend fun setServiceDesiredRunning(running: Boolean) {
            state.value = state.value.copy(serviceDesiredRunning = running)
        }
    }

    private class FakeNetworksSource(
        initial: List<SavedNetwork> = emptyList(),
    ) : NetworksSource {
        val state = MutableStateFlow(initial)
        override val networks: Flow<List<SavedNetwork>> = state
    }

    private class FakeConnectivityMonitor : ConnectivityMonitorPort {
        private val _hasPhysicalNetwork = MutableStateFlow(true)
        override val hasPhysicalNetwork: StateFlow<Boolean> = _hasPhysicalNetwork.asStateFlow()
        val discoveryBurstCalls = AtomicInteger(0)
        val cancelDiscoveryBurstCalls = AtomicInteger(0)
        val startCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)
        var onStart: (() -> Unit)? = null
        var onQuerySnapshot: (() -> Unit)? = null

        override fun querySnapshot(): NetworkConnectivityMonitor.ConnectivitySnapshot {
            onQuerySnapshot?.invoke()
            return NetworkConnectivityMonitor.ConnectivitySnapshot(
                hasPhysicalNetwork = _hasPhysicalNetwork.value,
                hasValidatedInternet = _hasPhysicalNetwork.value,
            )
        }

        override fun start() {
            startCalls.incrementAndGet()
            onStart?.invoke()
        }

        override fun stop() {
            stopCalls.incrementAndGet()
        }

        override fun triggerDiscoveryBurst() {
            discoveryBurstCalls.incrementAndGet()
        }

        override fun cancelDiscoveryBurst() {
            cancelDiscoveryBurstCalls.incrementAndGet()
        }
    }

    private class FakeScreenSleepMonitor(
        initialInteractive: Boolean = true,
        initialUnlocked: Boolean = initialInteractive,
        private val onStateChanged: ((ScreenSleepSnapshot) -> Unit)? = null,
    ) : ScreenSleepMonitorPort {
        @Volatile
        override var isStarted: Boolean = false

        @Volatile
        override var screenInteractive: Boolean = initialInteractive

        @Volatile
        override var userUnlocked: Boolean = initialUnlocked

        @Volatile
        var isCharging: Boolean = false

        @Volatile
        var isWirelessDebugging: Boolean = false

        override fun currentSnapshot() =
            ScreenSleepSnapshot(
                screenInteractive = screenInteractive,
                userUnlocked = userUnlocked,
                isCharging = isCharging,
                isWirelessDebugging = isWirelessDebugging,
            )

        override fun refresh(): ScreenSleepSnapshot = currentSnapshot()

        override fun start() {
            isStarted = true
        }

        override fun stop() {
            isStarted = false
        }

        fun emitScreenOn(keyguardLocked: Boolean) {
            screenInteractive = true
            userUnlocked = !keyguardLocked
            onStateChanged?.invoke(currentSnapshot())
        }

        fun emitUserPresent() {
            screenInteractive = true
            userUnlocked = true
            onStateChanged?.invoke(currentSnapshot())
        }

        fun emitScreenOff() {
            screenInteractive = false
            userUnlocked = false
            onStateChanged?.invoke(currentSnapshot())
        }

        fun emitChargingChanged(charging: Boolean) {
            isCharging = charging
            onStateChanged?.invoke(currentSnapshot())
        }

        fun emitWirelessDebuggingChanged(enabled: Boolean) {
            isWirelessDebugging = enabled
            onStateChanged?.invoke(currentSnapshot())
        }
    }

    private class FakePlatformBridge(
        val elapsedMs: AtomicLong = AtomicLong(1_000L),
        val wallClockMs: AtomicLong = AtomicLong(1_700_000_000_000L),
        var onForegroundStart: ((String) -> Unit)? = null,
    ) : VpnPlatformBridge {
        val fgStartCalls = AtomicInteger(0)
        val fgStopCalls = AtomicInteger(0)
        val fgStartTexts = CopyOnWriteArrayList<String>()
        val vpnStartTunCalls = AtomicInteger(0)
        val startedTunSpecs = CopyOnWriteArrayList<TunSpec>()
        val vpnStopTunCalls = AtomicInteger(0)
        var simulatedFgStartDelayMs: Long = 0L

        @Volatile
        var scheduledIdleAlarmElapsedMs: Long? = null
        val idleAlarmScheduleCalls = AtomicInteger(0)
        val idleAlarmCancelCalls = AtomicInteger(0)

        @Volatile
        var scheduledBoundaryAlarmWallMs: Long? = null
        val boundaryAlarmScheduleCalls = AtomicInteger(0)
        val boundaryAlarmCancelCalls = AtomicInteger(0)

        var onScheduleIdleAlarm: ((Long) -> Unit)? = null
        var onCancelIdleAlarm: (() -> Unit)? = null
        var onScheduleBoundaryAlarm: ((Long) -> Unit)? = null
        var onCancelBoundaryAlarm: (() -> Unit)? = null

        override fun prepareVpn(): Intent? = null

        override fun startVpnTun(spec: TunSpec) {
            vpnStartTunCalls.incrementAndGet()
            startedTunSpecs.add(spec)
        }

        override fun stopVpnTun() {
            vpnStopTunCalls.incrementAndGet()
        }

        override fun startForegroundService(text: String) {
            if (simulatedFgStartDelayMs > 0L) Thread.sleep(simulatedFgStartDelayMs)
            fgStartCalls.incrementAndGet()
            fgStartTexts.add(text)
            onForegroundStart?.invoke(text)
        }

        override fun stopForegroundService() {
            fgStopCalls.incrementAndGet()
        }

        override fun showToast(message: String) = Unit

        override fun getString(
            resId: Int,
            vararg formatArgs: Any,
        ): String = if (formatArgs.isEmpty()) "res:$resId" else "res:$resId:${formatArgs.joinToString(",")}"

        override fun currentElapsedRealtimeMs(): Long = elapsedMs.get()

        override fun currentTimeMillis(): Long = wallClockMs.get()

        override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) {
            onScheduleIdleAlarm?.invoke(triggerAtElapsedMs)
            scheduledIdleAlarmElapsedMs = triggerAtElapsedMs
            idleAlarmScheduleCalls.incrementAndGet()
        }

        override fun cancelIdleSleepAlarm() {
            onCancelIdleAlarm?.invoke()
            scheduledIdleAlarmElapsedMs = null
            idleAlarmCancelCalls.incrementAndGet()
        }

        override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) {
            onScheduleBoundaryAlarm?.invoke(triggerAtWallClockMs)
            scheduledBoundaryAlarmWallMs = triggerAtWallClockMs
            boundaryAlarmScheduleCalls.incrementAndGet()
        }

        override fun cancelBoundaryAlarm() {
            onCancelBoundaryAlarm?.invoke()
            scheduledBoundaryAlarmWallMs = null
            boundaryAlarmCancelCalls.incrementAndGet()
        }

        suspend fun fireIdleAlarm(controller: VpnController) {
            scheduledIdleAlarmElapsedMs = null
            controller.onSleepAlarmTriggered(SleepAlarmKind.Idle)
        }

        suspend fun fireBoundaryAlarm(controller: VpnController) {
            scheduledBoundaryAlarmWallMs = null
            controller.onSleepAlarmTriggered(SleepAlarmKind.ScheduleBoundary)
        }

        override fun logD(
            tag: String,
            msg: String,
        ) = Unit

        override fun logI(
            tag: String,
            msg: String,
        ) = Unit

        override fun logW(
            tag: String,
            msg: String,
        ) = Unit

        override fun logE(
            tag: String,
            msg: String,
            throwable: Throwable?,
        ) = Unit
    }

    private class CountingNativeBridge(
        private val failingName: String? = null,
        private val simulatedRunDelayMs: Long = 0L,
        private val simulatedRetainDelayMs: Long = 0L,
        private val onRun: (() -> Unit)? = null,
        private val onStopAll: (() -> Unit)? = null,
        private val infoJsonProvider: (() -> String?)? = null,
    ) : NativeEngineBridge {
        val runCalls = AtomicInteger(0)
        val retainCalls = AtomicInteger(0)
        val stopAllCalls = AtomicInteger(0)
        val startedTomls = CopyOnWriteArrayList<String>()

        override fun runNetworkInstance(config: String): Int {
            onRun?.invoke()
            if (simulatedRunDelayMs > 0L) Thread.sleep(simulatedRunDelayMs)
            runCalls.incrementAndGet()
            startedTomls.add(config)
            return if (failingName != null && config.contains("instance_name = \"$failingName\"")) {
                -1
            } else {
                0
            }
        }

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
            if (simulatedRetainDelayMs > 0L) Thread.sleep(simulatedRetainDelayMs)
            retainCalls.incrementAndGet()
            if (instanceNames == null) {
                stopAllCalls.incrementAndGet()
                onStopAll?.invoke()
            }
            return 0
        }

        override fun collectNetworkInfos(maxLength: Int): String? = infoJsonProvider?.invoke()

        override fun getLastError(): String = "simulated error for $failingName"
    }

    private fun network(
        name: String,
        enabled: Boolean = true,
        enableMagicDns: Boolean = false,
        dnsForwardServers: List<String>? = null,
        customHosts: List<String>? = null,
    ) = SavedNetwork(
        id = name,
        config =
            NetworkConfig(
                networkName = name,
                networkingMethod = NetworkingMethod.Standalone,
                listenerUrls = listOf("tcp://0.0.0.0:11010", "udp://0.0.0.0:11010"),
                enableMagicDns = enableMagicDns,
                dnsForwardServers = dnsForwardServers,
                customHosts = customHosts,
            ),
        enabled = enabled,
    )

    private suspend fun awaitCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
        }
    }

    @Test
    fun `starting 4 networks after deselecting 2 coalesces retain, pollWake, discoveryBurst, and foreground start`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val pollWakes = AtomicInteger(0)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = true,
                        socks5Port = 1080,
                        idleSleepMinutes = 0,
                    ),
                )
            val networksSource = FakeNetworksSource()
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                // Allow initial settings collector to apply enableVpn = false.
                delay(50L)

                // Start K=2 initial networks so they are running before deselection.
                val initialTwo = listOf(network("old-1"), network("old-2"))
                assertTrue(controller.startServiceWithNetworksAndAwait(initialTwo).isSuccess)
                assertEquals(setOf("old-1", "old-2"), controller.runningConfigsSnapshot().keys)

                // Reset counters to measure the deselect-2 + start-4 batch transition.
                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                val nextFour = (1..4).map { network("new-$it") }
                assertTrue(controller.startServiceWithNetworksAndAwait(nextFour).isSuccess)

                // Verify call-count reductions from acceptance criteria:
                // retainNetworkInstance: 1 (down from 6)
                // pollWakeSignal: 1 (down from 4)
                // triggerDiscoveryBurst: 1 (down from 4)
                // EasyTierForegroundService.start (no-TUN): 1 (down from 5)
                assertEquals(1, bridge.retainCalls.get())
                assertEquals(4, bridge.runCalls.get())
                assertEquals(1, pollWakes.get())
                assertEquals(1, connectivity.discoveryBurstCalls.get())
                assertEquals(1, platform.fgStartCalls.get())

                // Verify PortAvoidance assigned non-colliding ports across all 4 networks in the batch.
                val configs = controller.runningConfigsSnapshot()
                assertEquals(setOf("new-1", "new-2", "new-3", "new-4"), configs.keys)
                val socks5Ports = configs.values.mapNotNull { it.socks5Port }.toSet()
                assertEquals(4, socks5Ports.size)
                assertEquals(setOf(1080, 1081, 1082, 1083), socks5Ports)
                val tcpListenerPorts =
                    configs.values
                        .map { cfg ->
                            cfg.listenerUrls
                                .first { it.startsWith("tcp://") }
                                .substringAfterLast(':')
                                .toInt()
                        }.toSet()
                assertEquals(4, tcpListenerPorts.size)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `global SOCKS5 and DNS reload across 4 running networks uses 1 retain and 1 foreground start`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val pollWakes = AtomicInteger(0)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        dnsServers = listOf("udp://1.1.1.1:53"),
                        idleSleepMinutes = 0,
                    ),
                )
            val fourNetworks = (1..4).map { network("net-$it", enableMagicDns = true) }
            val networksSource = FakeNetworksSource(fourNetworks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(fourNetworks).isSuccess)
                assertEquals(4, controller.runningConfigsSnapshot().size)

                // Reset counters before triggering global SOCKS5 + DNS update.
                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        enableSocks5 = true,
                        socks5Port = 2080,
                        dnsServers = listOf("tls://223.5.5.5:853"),
                    )

                awaitCondition {
                    platform.fgStartCalls.get() == 1 &&
                        controller.runningConfigsSnapshot().values.all { it.enableSocks5 == true }
                }
                // Give a brief window to ensure no extra delayed calls fire.
                delay(50L)

                assertEquals(1, bridge.retainCalls.get())
                assertEquals(4, bridge.runCalls.get())
                assertEquals(1, pollWakes.get())
                assertEquals(1, connectivity.discoveryBurstCalls.get())
                assertEquals(1, platform.fgStartCalls.get())

                val reloaded = controller.runningConfigsSnapshot()
                assertEquals(setOf(2080, 2081, 2082, 2083), reloaded.values.mapNotNull { it.socks5Port }.toSet())
                assertTrue(reloaded.values.all { it.dnsForwardServers == listOf("tls://223.5.5.5:853") })
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `editing global DNS and custom hosts skips reload when no running network enables Magic DNS`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val pollWakes = AtomicInteger(0)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        dnsServers = listOf("udp://1.1.1.1:53"),
                        customHosts = listOf("10.0.0.2 host.lan"),
                        idleSleepMinutes = 0,
                    ),
                )
            val networks =
                listOf(
                    network(
                        name = "net-1",
                        enableMagicDns = false,
                        dnsForwardServers = listOf("udp://9.9.9.9:53"),
                        customHosts = listOf("10.0.0.9 stale.lan"),
                    ),
                    network(name = "net-2", enableMagicDns = false),
                )
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                val initialConfigs = controller.runningConfigsSnapshot()
                assertEquals(2, initialConfigs.size)
                assertTrue(initialConfigs.values.all { it.dnsForwardServers == null && it.customHosts == null })

                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                bridge.startedTomls.clear()
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        dnsServers = listOf("tls://223.5.5.5:853"),
                        customHosts = listOf("10.0.0.5 app.lan"),
                    )

                delay(120L)

                assertEquals(0, bridge.retainCalls.get())
                assertEquals(0, bridge.runCalls.get())
                assertTrue(bridge.startedTomls.isEmpty())
                assertEquals(0, pollWakes.get())
                assertEquals(0, connectivity.discoveryBurstCalls.get())
                assertEquals(0, platform.fgStartCalls.get())
                assertTrue(
                    controller.runningConfigsSnapshot().values.all {
                        it.dnsForwardServers == null && it.customHosts == null
                    },
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `editing global DNS or custom hosts with mixed networks reloads only Magic DNS networks`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val pollWakes = AtomicInteger(0)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        dnsServers = listOf("udp://1.1.1.1:53"),
                        customHosts = listOf("10.0.0.2 old.lan"),
                        idleSleepMinutes = 0,
                    ),
                )
            val networks =
                listOf(
                    network("plain-1", enableMagicDns = false),
                    network("magic-1", enableMagicDns = true),
                    network("plain-2", enableMagicDns = false),
                    network("magic-2", enableMagicDns = true),
                )
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                val initial = controller.runningConfigsSnapshot()
                assertNull(initial.getValue("plain-1").dnsForwardServers)
                assertNull(initial.getValue("plain-1").customHosts)
                assertNull(initial.getValue("plain-2").dnsForwardServers)
                assertNull(initial.getValue("plain-2").customHosts)
                assertEquals(listOf("udp://1.1.1.1:53"), initial.getValue("magic-1").dnsForwardServers)
                assertEquals(listOf("10.0.0.2 old.lan"), initial.getValue("magic-1").customHosts)
                assertEquals(listOf("udp://1.1.1.1:53"), initial.getValue("magic-2").dnsForwardServers)
                assertEquals(listOf("10.0.0.2 old.lan"), initial.getValue("magic-2").customHosts)

                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                bridge.startedTomls.clear()
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        dnsServers = listOf("tls://223.5.5.5:853"),
                        customHosts = listOf("10.0.0.8 new.lan"),
                    )

                awaitCondition {
                    platform.fgStartCalls.get() == 1 &&
                        controller.runningConfigsSnapshot().getValue("magic-1").dnsForwardServers ==
                        listOf("tls://223.5.5.5:853") &&
                        controller.runningConfigsSnapshot().getValue("magic-2").customHosts ==
                        listOf("10.0.0.8 new.lan")
                }
                delay(50L)

                assertEquals(1, bridge.retainCalls.get())
                assertEquals(2, bridge.runCalls.get())
                assertEquals(1, pollWakes.get())
                assertEquals(1, connectivity.discoveryBurstCalls.get())
                assertEquals(1, platform.fgStartCalls.get())
                assertTrue(bridge.startedTomls.any { it.contains("instance_name = \"magic-1\"") })
                assertTrue(bridge.startedTomls.any { it.contains("instance_name = \"magic-2\"") })
                assertTrue(bridge.startedTomls.none { it.contains("instance_name = \"plain-1\"") })
                assertTrue(bridge.startedTomls.none { it.contains("instance_name = \"plain-2\"") })

                val after = controller.runningConfigsSnapshot()
                assertNull(after.getValue("plain-1").dnsForwardServers)
                assertNull(after.getValue("plain-1").customHosts)
                assertNull(after.getValue("plain-2").dnsForwardServers)
                assertNull(after.getValue("plain-2").customHosts)
                assertEquals(listOf("tls://223.5.5.5:853"), after.getValue("magic-1").dnsForwardServers)
                assertEquals(listOf("10.0.0.8 new.lan"), after.getValue("magic-1").customHosts)
                assertEquals(listOf("tls://223.5.5.5:853"), after.getValue("magic-2").dnsForwardServers)
                assertEquals(listOf("10.0.0.8 new.lan"), after.getValue("magic-2").customHosts)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `SOCKS5 change followed by DNS change within debounce still reloads all running networks`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        dnsServers = listOf("udp://1.1.1.1:53"),
                        idleSleepMinutes = 0,
                    ),
                )
            val networks =
                listOf(
                    network("plain-1", enableMagicDns = false),
                    network("magic-1", enableMagicDns = true),
                )
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 80L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                bridge.startedTomls.clear()
                platform.fgStartCalls.set(0)

                // Emit SOCKS5 change, then DNS-only change within the debounce window.
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        enableSocks5 = true,
                        socks5Port = 2080,
                    )
                delay(15L)
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        dnsServers = listOf("tls://223.5.5.5:853"),
                    )

                awaitCondition {
                    platform.fgStartCalls.get() == 1 &&
                        controller.runningConfigsSnapshot().values.all { it.enableSocks5 == true }
                }
                delay(50L)

                assertEquals(1, bridge.retainCalls.get())
                assertEquals(2, bridge.runCalls.get())
                val reloaded = controller.runningConfigsSnapshot()
                assertEquals(setOf(2080, 2081), reloaded.values.mapNotNull { it.socks5Port }.toSet())
                assertNull(reloaded.getValue("plain-1").dnsForwardServers)
                assertEquals(listOf("tls://223.5.5.5:853"), reloaded.getValue("magic-1").dnsForwardServers)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `toggling enableMagicDns from false to true injects global DNS and restarts only that network`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        dnsServers = listOf("tls://223.5.5.5:853"),
                        customHosts = listOf("10.0.0.10 svc.lan"),
                        idleSleepMinutes = 0,
                    ),
                )
            val net1 = network("net-1", enableMagicDns = false)
            val net2 = network("net-2", enableMagicDns = false)
            val networksSource = FakeNetworksSource(listOf(net1, net2))
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(net1, net2)).isSuccess)
                assertTrue(
                    controller.runningConfigsSnapshot().values.all {
                        it.dnsForwardServers == null && it.customHosts == null
                    },
                )

                bridge.retainCalls.set(0)
                bridge.runCalls.set(0)
                bridge.startedTomls.clear()

                val net1MagicDns = net1.copy(config = net1.config.copy(enableMagicDns = true))
                assertTrue(controller.startNetworkAndAwait(net1MagicDns).isSuccess)

                assertEquals(1, bridge.runCalls.get())
                assertTrue(bridge.startedTomls.single().contains("instance_name = \"net-1\""))
                val after = controller.runningConfigsSnapshot()
                assertEquals(true, after.getValue("net-1").enableMagicDns)
                assertEquals(listOf("tls://223.5.5.5:853"), after.getValue("net-1").dnsForwardServers)
                assertEquals(listOf("10.0.0.10 svc.lan"), after.getValue("net-1").customHosts)
                assertEquals(false, after.getValue("net-2").enableMagicDns)
                assertNull(after.getValue("net-2").dnsForwardServers)
                assertNull(after.getValue("net-2").customHosts)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `partial failure in batch keeps surviving networks running and emits error for failed network`() =
        runBlocking {
            val bridge = CountingNativeBridge(failingName = "net-2")
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = false, idleSleepMinutes = 0))
            val networks = (1..3).map { network("net-$it") }
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                val errors = CopyOnWriteArrayList<String>()
                val errorJob =
                    async(Dispatchers.IO) {
                        controller.serviceErrors.collect { errors.add(it) }
                    }
                delay(20L)

                assertTrue(controller.startService(networks).isSuccess)
                awaitCondition {
                    controller.runningConfigsSnapshot().keys == setOf("net-1", "net-3") && errors.isNotEmpty()
                }

                assertTrue(controller.serviceRunning.value)
                assertEquals(setOf("net-1", "net-3"), controller.runningConfigsSnapshot().keys)
                assertTrue(engine.states.value["net-2"] is InstanceState.Error)
                assertEquals(1, platform.fgStartCalls.get())
                assertEquals(1, connectivity.discoveryBurstCalls.get())
                errorJob.cancel()
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `exitSleep acquires startMutex while enterSleep stopAll is blocked and delayed teardown does not stop woken instances`() =
        runBlocking {
            val stopAllEntered = CompletableDeferred<Unit>()
            val allowStopAllFinish = CompletableDeferred<Unit>()
            val blockNextStopAll = AtomicBoolean(false)

            val bridge =
                CountingNativeBridge(
                    onStopAll = {
                        if (blockNextStopAll.compareAndSet(true, false)) {
                            stopAllEntered.complete(Unit)
                            runBlocking { allowStopAllFinish.await() }
                        }
                    },
                )
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("wake-1"), network("wake-2"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                assertEquals(setOf("wake-1", "wake-2"), controller.runningConfigsSnapshot().keys)

                // Simulate screen off + idle past 1 minute so enterSleep proceeds.
                sleepMonitor.screenInteractive = false
                elapsedMs.set(1_000L + 120_000L)
                blockNextStopAll.set(true)

                val enterSleepJob = async(Dispatchers.IO) { controller.enterSleep() }
                withTimeout(2_000L) { stopAllEntered.await() }

                // While enterSleep's engine.stopAll() is blocked, startMutex MUST already be released.
                assertFalse("startMutex must be released before engine.stopAll()", controller.isStartMutexLocked())
                assertTrue(controller.isSleeping.value)

                // Trigger exitSleep concurrently while stopAll is still blocked.
                sleepMonitor.screenInteractive = true
                val exitSleepJob = async(Dispatchers.IO) { controller.exitSleep() }

                // exitSleep must acquire startMutex immediately and flip isSleeping to false
                // even before stopAll is unblocked!
                awaitCondition(timeoutMs = 2_000L) { !controller.isSleeping.value }

                // Now unblock enterSleep's stopAll and wait for both to finish.
                allowStopAllFinish.complete(Unit)
                withTimeout(3_000L) {
                    enterSleepJob.await()
                    exitSleepJob.await()
                }

                // Instances woken by exitSleep must still be running.
                assertFalse(controller.isSleeping.value)
                assertEquals(setOf("wake-1", "wake-2"), controller.runningConfigsSnapshot().keys)
                assertTrue(engine.states.value["wake-1"] is InstanceState.Running)
                assertTrue(engine.states.value["wake-2"] is InstanceState.Running)
            } finally {
                if (!allowStopAllFinish.isCompleted) allowStopAllFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `delayed enterSleep teardown after exitSleep completed does not stop newly started instances`() =
        runBlocking {
            val fgEntered = CompletableDeferred<Unit>()
            val allowFgResume = CompletableDeferred<Unit>()
            val pauseNextSleepFg = AtomicBoolean(false)

            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("wake-a"), network("wake-b"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            platform.onForegroundStart = {
                if (pauseNextSleepFg.compareAndSet(true, false)) {
                    fgEntered.complete(Unit)
                    runBlocking { allowFgResume.await() }
                }
            }
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Pause enterSleep right before engine.stopAll() (inside foreground service notification).
                sleepMonitor.screenInteractive = false
                elapsedMs.set(1_000L + 120_000L)
                pauseNextSleepFg.set(true)

                val enterSleepJob = async(Dispatchers.IO) { controller.enterSleep() }
                withTimeout(2_000L) { fgEntered.await() }

                // Run exitSleep to completion BEFORE enterSleep reaches engine.stopAll().
                sleepMonitor.screenInteractive = true
                controller.exitSleep()
                assertEquals(setOf("wake-a", "wake-b"), controller.runningConfigsSnapshot().keys)

                // Now let stale enterSleep resume; epoch guard must prevent it from calling stopAll().
                val stopAllAfterWake = bridge.stopAllCalls.get()
                allowFgResume.complete(Unit)
                withTimeout(2_000L) { enterSleepJob.await() }

                assertEquals(stopAllAfterWake, bridge.stopAllCalls.get())
                assertFalse(controller.isSleeping.value)
                assertTrue(engine.states.value["wake-a"] is InstanceState.Running)
                assertTrue(engine.states.value["wake-b"] is InstanceState.Running)
            } finally {
                if (!allowFgResume.isCompleted) allowFgResume.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `benchmark simulated N=5 network start and global reload before vs after`() =
        runBlocking {
            val n = 5
            val k = 2
            val retainDelayMs = 15L
            val runDelayMs = 10L
            val fgStartDelayMs = 10L

            // --- Baseline simulation (sequential per-network stop/start/fgStart) ---
            val baselineBridge =
                CountingNativeBridge(
                    simulatedRunDelayMs = runDelayMs,
                    simulatedRetainDelayMs = retainDelayMs,
                )
            val baselineStartNs = System.nanoTime()
            // K deselected stops + N sequential starts (each with syncCoreInstances + run + fgStart) + 1 trailing fgStart
            repeat(k) { baselineBridge.retainNetworkInstance(arrayOf("kept")) }
            repeat(n) { i ->
                baselineBridge.retainNetworkInstance(arrayOf("kept"))
                baselineBridge.runNetworkInstance("instance_name = \"net-$i\"")
                Thread.sleep(fgStartDelayMs)
            }
            Thread.sleep(fgStartDelayMs) // trailing no-TUN startForegroundService
            val baselineStartMs = (System.nanoTime() - baselineStartNs) / 1_000_000L
            val baselineStartRetains = baselineBridge.retainCalls.get()
            val baselineStartFgStarts = n + 1

            baselineBridge.retainCalls.set(0)
            baselineBridge.runCalls.set(0)
            val baselineReloadNs = System.nanoTime()
            repeat(n) { i ->
                baselineBridge.retainNetworkInstance(arrayOf("other")) // engine.stop
                baselineBridge.retainNetworkInstance(arrayOf("other")) // engine.start syncCore
                baselineBridge.runNetworkInstance("instance_name = \"net-$i\"")
                Thread.sleep(fgStartDelayMs)
            }
            val baselineReloadMs = (System.nanoTime() - baselineReloadNs) / 1_000_000L
            val baselineReloadRetains = baselineBridge.retainCalls.get()
            val baselineReloadFgStarts = n

            // --- Batched implementation (actual VpnController + EasyTierEngine) ---
            val batchedBridge =
                CountingNativeBridge(
                    simulatedRunDelayMs = runDelayMs,
                    simulatedRetainDelayMs = retainDelayMs,
                )
            val pollWakes = AtomicInteger(0)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = batchedBridge,
                    ioDispatcher = Dispatchers.IO,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        idleSleepMinutes = 0,
                    ),
                )
            val networksSource = FakeNetworksSource()
            val platform =
                FakePlatformBridge(elapsedMs).apply {
                    simulatedFgStartDelayMs = fgStartDelayMs
                }
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 10L,
                )
            try {
                delay(50L)
                // Seed K=2 running networks before measuring deselect-2 + start-5.
                val oldTwo = (1..k).map { network("old-$it") }
                assertTrue(controller.startServiceWithNetworksAndAwait(oldTwo).isSuccess)

                batchedBridge.retainCalls.set(0)
                batchedBridge.runCalls.set(0)
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                val fiveNetworks = (1..n).map { network("bench-$it") }
                val batchedStartNs = System.nanoTime()
                assertTrue(controller.startServiceWithNetworksAndAwait(fiveNetworks).isSuccess)
                val batchedStartMs = (System.nanoTime() - batchedStartNs) / 1_000_000L
                val batchedStartRetains = batchedBridge.retainCalls.get()
                val batchedStartFgStarts = platform.fgStartCalls.get()
                val batchedStartPolls = pollWakes.get()
                val batchedStartBursts = connectivity.discoveryBurstCalls.get()

                assertEquals(1, batchedStartRetains)
                assertEquals(1, batchedStartFgStarts)
                assertEquals(1, batchedStartPolls)
                assertEquals(1, batchedStartBursts)

                // Measure global SOCKS5 reload across N=5 running networks.
                batchedBridge.retainCalls.set(0)
                batchedBridge.runCalls.set(0)
                pollWakes.set(0)
                connectivity.discoveryBurstCalls.set(0)
                platform.fgStartCalls.set(0)

                val batchedReloadNs = System.nanoTime()
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        enableSocks5 = true,
                        socks5Port = 3080,
                    )
                awaitCondition {
                    platform.fgStartCalls.get() == 1 &&
                        controller.runningConfigsSnapshot().values.all { it.enableSocks5 == true }
                }
                val batchedReloadMs = (System.nanoTime() - batchedReloadNs) / 1_000_000L
                val batchedReloadRetains = batchedBridge.retainCalls.get()
                val batchedReloadFgStarts = platform.fgStartCalls.get()

                assertEquals(1, batchedReloadRetains)
                assertEquals(1, batchedReloadFgStarts)

                println(
                    "BENCHMARK N=$n (K=$k deselected) start: " +
                        "before=${baselineStartMs}ms (retain=$baselineStartRetains, " +
                        "fgStart=$baselineStartFgStarts, pollWake=$n, burst=$n) -> " +
                        "after=${batchedStartMs}ms (retain=$batchedStartRetains, " +
                        "fgStart=$batchedStartFgStarts, pollWake=$batchedStartPolls, " +
                        "burst=$batchedStartBursts)",
                )
                println(
                    "BENCHMARK N=$n global reload: " +
                        "before=${baselineReloadMs}ms (retain=$baselineReloadRetains, " +
                        "fgStart=$baselineReloadFgStarts, pollWake=$n, burst=$n) -> " +
                        "after=${batchedReloadMs}ms (retain=$batchedReloadRetains, " +
                        "fgStart=$batchedReloadFgStarts, pollWake=${pollWakes.get()}, " +
                        "burst=${connectivity.discoveryBurstCalls.get()})",
                )
                assertTrue(
                    "Batched start (${batchedStartMs}ms) should be faster than baseline (${baselineStartMs}ms)",
                    batchedStartMs < baselineStartMs,
                )
                assertTrue(
                    "Batched reload (${batchedReloadMs}ms) should be faster than baseline (${baselineReloadMs}ms)",
                    batchedReloadMs < baselineReloadMs,
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `startNetwork reloads only modified network when exitNodes changes and leaves other running networks untouched`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = false, idleSleepMinutes = 0))
            val netA = network("net-a")
            val netB = network("net-b")
            val networksSource = FakeNetworksSource(listOf(netA, netB))
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleep = FakeScreenSleepMonitor(initialInteractive = true)
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleep },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(netA, netB)).isSuccess)
                awaitCondition {
                    controller.runningConfigsSnapshot().keys == setOf("net-a", "net-b")
                }

                bridge.startedTomls.clear()
                bridge.runCalls.set(0)

                // 1. Pick exit node for net-a -> only net-a reloads with exit_nodes in TOML
                val netAWithExit = netA.copy(config = netA.config.copy(exitNodes = listOf("10.144.144.5")))
                controller.startNetwork(netAWithExit)
                awaitCondition {
                    controller.runningConfigsSnapshot()["net-a"]?.exitNodes == listOf("10.144.144.5")
                }

                assertEquals(1, bridge.runCalls.get())
                assertEquals(1, bridge.startedTomls.size)
                val setToml = bridge.startedTomls.single()
                assertTrue(setToml.contains("instance_name = \"net-a\""))
                assertTrue(setToml.contains("exit_nodes = [\"10.144.144.5\"]"))
                assertFalse(setToml.contains("instance_name = \"net-b\""))
                assertEquals(null, controller.runningConfigsSnapshot()["net-b"]?.exitNodes)

                // Verify TunRoutePlanner includes 0.0.0.0/0 for net-a with active exit node
                val runningInfo =
                    com.easytier.android.data.model.NetworkInstanceRunningInfo(
                        myNodeInfo =
                            com.easytier.android.data.model.MyNodeInfo(
                                virtualIpv4 =
                                    com.easytier.android.data.model.Ipv4Inet(
                                        address =
                                            com.easytier.android.data.model
                                                .Ipv4Addr(0x0A909002L),
                                        networkLength = 24,
                                    ),
                            ),
                        routes =
                            listOf(
                                com.easytier.android.data.model.Route(
                                    peerId = 2L,
                                    ipv4Addr =
                                        com.easytier.android.data.model.Ipv4Inet(
                                            address =
                                                com.easytier.android.data.model
                                                    .Ipv4Addr(0x0A909005L),
                                            networkLength = 24,
                                        ),
                                    proxyCidrs = listOf("0.0.0.0/0"),
                                ),
                            ),
                        running = true,
                    )
                val specWithExit = TunRoutePlanner.plan("net-a", controller.runningConfigsSnapshot()["net-a"]!!, runningInfo)!!
                assertTrue("0.0.0.0/0" in specWithExit.routes.map { it.format() })

                // 2. Clear exit node (None) for net-a -> only net-a reloads without exit_nodes, default route drops
                bridge.startedTomls.clear()
                bridge.runCalls.set(0)
                val netACleared = netAWithExit.copy(config = netAWithExit.config.copy(exitNodes = null))
                controller.startNetwork(netACleared)
                awaitCondition {
                    controller.runningConfigsSnapshot()["net-a"]?.exitNodes == null
                }

                assertEquals(1, bridge.runCalls.get())
                val clearToml = bridge.startedTomls.single()
                assertTrue(clearToml.contains("instance_name = \"net-a\""))
                assertFalse(clearToml.contains("exit_nodes ="))
                assertTrue("net-b" in controller.runningConfigsSnapshot())

                val specCleared = TunRoutePlanner.plan("net-a", controller.runningConfigsSnapshot()["net-a"]!!, runningInfo)!!
                assertFalse("0.0.0.0/0" in specCleared.routes.map { it.format() })
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `updateSubnetRouting hot-reloads TUN via reconcileTunLocked without restarting Rust core instance`() =
        runBlocking {
            val infoJson =
                """
                {
                  "map": {
                    "office-mesh": {
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": 177246210 }, "network_length": 24 }
                      },
                      "routes": [
                        {
                          "peer_id": 2,
                          "ipv4_addr": { "address": { "addr": 177246213 }, "network_length": 24 },
                          "hostname": "home-router",
                          "proxy_cidrs": ["192.168.1.0/24", "10.50.0.0/16"]
                        }
                      ],
                      "running": true
                    }
                  }
                }
                """.trimIndent()
            val bridge = CountingNativeBridge(infoJsonProvider = { infoJson })
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = true, idleSleepMinutes = 0))
            val officeNet = network("office-mesh")
            val networksSource = FakeNetworksSource(listOf(officeNet))
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleep = FakeScreenSleepMonitor(initialInteractive = true)
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleep },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 20L,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(officeNet)).isSuccess)
                awaitCondition {
                    platform.startedTunSpecs
                        .lastOrNull()
                        ?.routes
                        ?.any { it.format() == "192.168.1.0/24" } == true
                }
                val initialSpec = platform.startedTunSpecs.last()
                assertEquals(
                    listOf("10.50.0.0/16", "10.144.144.0/24", "192.168.1.0/24"),
                    initialSpec.routes.map { it.format() },
                )

                bridge.runCalls.set(0)
                val tunCountBefore = platform.startedTunSpecs.size

                // 1. Exclude 192.168.1.0/24 -> hot-reloads TUN without restarting Rust core
                val excludedNet =
                    officeNet.copy(
                        config = officeNet.config.copy(excludedPeerSubnets = listOf("192.168.1.0/24")),
                    )
                controller.updateSubnetRouting(excludedNet)
                awaitCondition {
                    platform.startedTunSpecs.size > tunCountBefore
                }
                assertEquals(0, bridge.runCalls.get())
                assertEquals(
                    listOf("10.50.0.0/16", "10.144.144.0/24"),
                    platform.startedTunSpecs
                        .last()
                        .routes
                        .map { it.format() },
                )

                // 2. Disable acceptPeerSubnets -> omits all remote subnets without restarting Rust core
                val tunCountBeforeOff = platform.startedTunSpecs.size
                val offNet =
                    excludedNet.copy(
                        config = excludedNet.config.copy(acceptPeerSubnets = false),
                    )
                controller.updateSubnetRouting(offNet)
                awaitCondition {
                    platform.startedTunSpecs.size > tunCountBeforeOff
                }
                assertEquals(0, bridge.runCalls.get())
                assertEquals(
                    listOf("10.144.144.0/24"),
                    platform.startedTunSpecs
                        .last()
                        .routes
                        .map { it.format() },
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `atomic VPN disable with SOCKS5 enable tears down TUN and reloads running instance with SOCKS5`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        enableSocks5 = false,
                        socks5Port = 1080,
                        idleSleepMinutes = 0,
                    ),
                )
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = FakeNetworksSource(),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 10L,
                )
            try {
                delay(50L)
                val net = network("mesh-main")
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(net)).isSuccess)
                assertEquals(false, controller.runningConfigsSnapshot()["mesh-main"]?.enableSocks5)

                // Simulate atomic SettingsRepository.disableVpnWithSocks5() emission
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        enableVpn = false,
                        enableSocks5 = true,
                    )

                awaitCondition {
                    platform.vpnStopTunCalls.get() >= 1 &&
                        controller.runningConfigsSnapshot()["mesh-main"]?.enableSocks5 == true &&
                        controller.runningConfigsSnapshot()["mesh-main"]?.socks5Port == 1080
                }

                assertTrue(platform.vpnStopTunCalls.get() >= 1)
                assertEquals(true, controller.runningConfigsSnapshot()["mesh-main"]?.enableSocks5)
                assertEquals(1080, controller.runningConfigsSnapshot()["mesh-main"]?.socks5Port)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `restarting service resets sleepScheduleDeadlineMs and sleepScheduleKey before re-evaluation`() =
        runBlocking {
            val runEntered = CompletableDeferred<Unit>()
            val allowRunFinish = CompletableDeferred<Unit>()
            val blockNextRun = AtomicBoolean(false)

            val bridge =
                CountingNativeBridge(
                    onRun = {
                        if (blockNextRun.compareAndSet(true, false)) {
                            runEntered.complete(Unit)
                            runBlocking { allowRunFinish.await() }
                        }
                    },
                )
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        sleepScheduleEnabled = true,
                        sleepScheduleStartMinutes = 23 * 60,
                        sleepScheduleEndMinutes = 7 * 60,
                    ),
                )
            val networks = listOf(network("sched-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val allowStartMonitorFinish = CompletableDeferred<Unit>()

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                val (initialDeadline, initialKey) = controller.sleepScheduleSnapshot()
                assertTrue("Expected positive sleep schedule deadline", initialDeadline > 0L)
                assertEquals(23 * 60 to 7 * 60, initialKey)

                // Single-network JNI start must run outside startMutex.
                blockNextRun.set(true)
                controller.startNetwork(network("sched-2"))
                withTimeout(2_000L) { runEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before single-network JNI start")

                // Pause startServiceAsync before evaluateScreenSleepState() via unlocked connectivityMonitor.start().
                val startMonitorEntered = CompletableDeferred<Unit>()
                val blockNextStartMonitor = AtomicBoolean(true)
                connectivity.onStart = {
                    if (blockNextStartMonitor.compareAndSet(true, false)) {
                        startMonitorEntered.complete(Unit)
                        runBlocking { allowStartMonitorFinish.await() }
                    }
                }

                // Restarting the service must immediately clear sleepScheduleDeadlineMs and sleepScheduleKey.
                assertTrue(controller.startService(networks).isSuccess)
                assertEquals(0L to null, controller.sleepScheduleSnapshot())
                withTimeout(2_000L) { startMonitorEntered.await() }
                awaitStartMutexUnlocked(
                    controller,
                    "startMutex must be released during startServiceAsync connectivityMonitor.start()",
                )

                // Release blocked I/O and verify the restarted service schedules a fresh boundary.
                allowStartMonitorFinish.complete(Unit)
                allowRunFinish.complete(Unit)
                awaitCondition {
                    val (deadline, key) = controller.sleepScheduleSnapshot()
                    deadline > 0L && key == (23 * 60 to 7 * 60)
                }
            } finally {
                connectivity.onStart = null
                if (!allowStartMonitorFinish.isCompleted) allowStartMonitorFinish.complete(Unit)
                if (!allowRunFinish.isCompleted) allowRunFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `enterSleep preserves screenInteractive early return and resets idle countdown on keep-awake release`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = true,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("hold-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor =
                FakeScreenSleepMonitor(initialInteractive = true).apply {
                    isCharging = true
                }

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                assertEquals(setOf("hold-1"), controller.runningConfigsSnapshot().keys)

                // Unplug charger while screen is still interactive and advance past idleSleepMinutes.
                // enterSleep must return early before clearing keepAwakeHoldActive.
                sleepMonitor.isCharging = false
                elapsedMs.set(1_000L + 120_000L)
                controller.enterSleep()
                assertFalse(controller.isSleeping.value)

                // Turn screen off and invoke enterSleep: because keepAwakeHoldActive was preserved,
                // this call must release the hold, reset the countdown from nowElapsed, and stay awake.
                sleepMonitor.screenInteractive = false
                controller.enterSleep()
                assertFalse(controller.isSleeping.value)
                assertEquals(setOf("hold-1"), controller.runningConfigsSnapshot().keys)

                // 30s after release is still under idleSleepMinutes (60s), so enterSleep stays awake.
                elapsedMs.addAndGet(30_000L)
                controller.enterSleep()
                assertFalse(controller.isSleeping.value)

                // Once full idleSleepMinutes has elapsed after keep-awake release, enterSleep sleeps.
                elapsedMs.addAndGet(35_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `single network start resolves global settings, port avoidance, and failure reporting consistently with batch`() =
        runBlocking {
            val bridge = CountingNativeBridge(failingName = "fail-net")
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        enableSocks5 = true,
                        socks5Port = 1080,
                        dnsServers = listOf("udp://1.1.1.1:53"),
                        idleSleepMinutes = 0,
                    ),
                )
            val initialBatch = listOf(network("net-1", enableMagicDns = true), network("net-2", enableMagicDns = true))
            val networksSource = FakeNetworksSource(initialBatch)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                val errors = CopyOnWriteArrayList<String>()
                val errorJob =
                    async(Dispatchers.IO) {
                        controller.serviceErrors.collect { errors.add(it) }
                    }
                delay(20L)

                assertTrue(controller.startServiceWithNetworksAndAwait(initialBatch).isSuccess)
                val batchConfigs = controller.runningConfigsSnapshot()
                assertEquals(setOf("net-1", "net-2"), batchConfigs.keys)
                assertEquals(setOf(1080, 1081), batchConfigs.values.mapNotNull { it.socks5Port }.toSet())
                assertTrue(batchConfigs.values.all { it.dnsForwardServers == listOf("udp://1.1.1.1:53") })

                // Start a 3rd network through the single-network startNetworkLocked path.
                controller.startNetwork(network("net-3", enableMagicDns = true))
                awaitCondition { "net-3" in controller.runningConfigsSnapshot() }

                val allConfigs = controller.runningConfigsSnapshot()
                val singleConfig = allConfigs.getValue("net-3")
                assertEquals(true, singleConfig.enableSocks5)
                assertEquals(1082, singleConfig.socks5Port)
                assertEquals(listOf("udp://1.1.1.1:53"), singleConfig.dnsForwardServers)
                val tcpListenerPorts =
                    allConfigs.values
                        .map { cfg ->
                            cfg.listenerUrls
                                .first { it.startsWith("tcp://") }
                                .substringAfterLast(':')
                                .toInt()
                        }.toSet()
                assertEquals(3, tcpListenerPorts.size)

                // Verify single-network failure reporting matches batch failure formatting.
                controller.startNetwork(network("fail-net"))
                awaitCondition { errors.isNotEmpty() }
                val expectedError =
                    platform.getString(
                        R.string.error_instance_start_failed,
                        "fail-net",
                        "simulated error for fail-net",
                    )
                assertEquals(listOf(expectedError), errors.toList())
                assertEquals(setOf("net-1", "net-2", "net-3"), controller.runningConfigsSnapshot().keys)
                errorJob.cancel()
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    private fun wallClockAt(
        hour: Int,
        minute: Int,
        dayOffset: Int = 0,
        zone: TimeZone = TimeZone.getDefault(),
    ): Long =
        Calendar
            .getInstance(zone)
            .apply {
                set(2026, Calendar.JANUARY, 15 + dayOffset, hour, minute, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

    @Test
    fun `idle sleep schedules elapsed alarm, coalesces traffic extensions, re-arms remaining delay, and sleeps on expiry`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("idle-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            var onSleepMonitorChanged: ((ScreenSleepSnapshot) -> Unit)? = null

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        onSleepMonitorChanged = onChanged
                        sleepMonitor
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(0, platform.idleAlarmScheduleCalls.get())

                // Turn screen off at t=10_000 (lastActiveTrafficAtMs=10_000, idle=5m=300_000ms) -> alarm at 310_000.
                sleepMonitor.screenInteractive = false
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 310_000L }
                assertEquals(310_000L, platform.scheduledIdleAlarmElapsedMs)
                assertEquals(1, platform.idleAlarmScheduleCalls.get())

                // Frequent traffic updates extend lastActiveTrafficAtMs while screen is off.
                // Existing earlier alarm (310_000) must be kept with zero extra AlarmManager IPCs.
                elapsedMs.set(50_000L)
                engine.markTrafficActiveNow()
                delay(40L)
                elapsedMs.set(100_000L)
                engine.markTrafficActiveNow()
                delay(40L)
                assertEquals(310_000L, platform.scheduledIdleAlarmElapsedMs)
                assertEquals(1, platform.idleAlarmScheduleCalls.get())
                assertFalse(controller.isSleeping.value)

                // Earlier alarm fires at t=310_000, but last traffic was at t=100_000 (new deadline=400_000).
                // Controller must stay awake and re-arm the remaining 90_000ms (deadline=400_000).
                elapsedMs.set(310_000L)
                platform.fireIdleAlarm(controller)
                assertFalse(controller.isSleeping.value)
                assertEquals(400_000L, platform.scheduledIdleAlarmElapsedMs)
                assertEquals(2, platform.idleAlarmScheduleCalls.get())

                // Re-armed alarm fires at t=400_000 with no further traffic -> enters sleep & clears alarm.
                elapsedMs.set(400_000L)
                platform.fireIdleAlarm(controller)
                assertTrue(controller.isSleeping.value)
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())
                assertNull(platform.scheduledIdleAlarmElapsedMs)

                // Screen turns back on -> wakes up without leaving any idle alarm armed.
                sleepMonitor.screenInteractive = true
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                awaitCondition { !controller.isSleeping.value }
                assertNull(platform.scheduledIdleAlarmElapsedMs)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `idle alarm cancels on Awake transition, reschedules when idleSleepMinutes shrinks, and cancels on stop`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 10,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("cancel-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            var onSleepMonitorChanged: ((ScreenSleepSnapshot) -> Unit)? = null

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        onSleepMonitorChanged = onChanged
                        sleepMonitor
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Arm 10-minute idle alarm (10_000 + 600_000 = 610_000).
                sleepMonitor.screenInteractive = false
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 610_000L }
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Shrinking idleSleepMinutes to 2m must reschedule to the earlier deadline (130_000).
                settingsSource.state.value = settingsSource.state.value.copy(idleSleepMinutes = 2)
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 130_000L }

                // Transitioning to Awake (screen on) cancels the idle alarm.
                sleepMonitor.screenInteractive = true
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                awaitCondition {
                    platform.scheduledIdleAlarmElapsedMs == null && platform.idleAlarmCancelCalls.get() == 1
                }
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(1, platform.idleAlarmCancelCalls.get())

                // Arm again and stop service -> in-memory deadline clears immediately and cancel IPC runs on IO.
                sleepMonitor.screenInteractive = false
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 130_000L }
                assertEquals(130_000L, platform.scheduledIdleAlarmElapsedMs)

                controller.stopService()
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())
                awaitCondition {
                    platform.scheduledIdleAlarmElapsedMs == null && platform.idleAlarmCancelCalls.get() == 2
                }
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(2, platform.idleAlarmCancelCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `scheduled sleep boundary alarms enter and exit sleep across overnight window and reschedule on settings or clock changes`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val wallClockMs = AtomicLong(wallClockAt(hour = 22, minute = 50))
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        sleepScheduleEnabled = true,
                        sleepScheduleStartMinutes = 23 * 60,
                        sleepScheduleEndMinutes = 7 * 60,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("sched-alarm-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs, wallClockMs = wallClockMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = false)
            var onSleepMonitorChanged: ((ScreenSleepSnapshot) -> Unit)? = null

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        onSleepMonitorChanged = onChanged
                        sleepMonitor
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // At 22:50 (outside 23:00-07:00), controller is awake with RTC boundary alarm at 23:00.
                val startBoundary2300 = wallClockAt(hour = 23, minute = 0)
                assertFalse(controller.isSleeping.value)
                assertEquals(startBoundary2300, platform.scheduledBoundaryAlarmWallMs)
                assertNull(platform.scheduledIdleAlarmElapsedMs)

                // Advance to 23:00 (after >1m idle) and fire boundary alarm -> enters sleep and schedules 07:00 next day.
                elapsedMs.set(10_000L + 120_000L)
                wallClockMs.set(startBoundary2300)
                platform.fireBoundaryAlarm(controller)

                val endBoundary0700 = wallClockAt(hour = 7, minute = 0, dayOffset = 1)
                assertTrue(controller.isSleeping.value)
                assertEquals(endBoundary0700, platform.scheduledBoundaryAlarmWallMs)

                // Advance to 07:00 next day while screen stays OFF and fire boundary alarm -> exits sleep and schedules 23:00.
                wallClockMs.set(endBoundary0700)
                platform.fireBoundaryAlarm(controller)

                val nextStartBoundary2300 = wallClockAt(hour = 23, minute = 0, dayOffset = 1)
                assertFalse(controller.isSleeping.value)
                assertEquals(setOf("sched-alarm-1"), controller.runningConfigsSnapshot().keys)
                assertEquals(nextStartBoundary2300, platform.scheduledBoundaryAlarmWallMs)

                // Simulate ACTION_TIME_CHANGED jumping clock forward to 23:30 next day -> reschedules boundary to 07:00 day+2.
                wallClockMs.set(wallClockAt(hour = 23, minute = 30, dayOffset = 1))
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                val expectedBoundary = wallClockAt(hour = 7, minute = 0, dayOffset = 2)
                awaitCondition { platform.scheduledBoundaryAlarmWallMs == expectedBoundary }
                assertEquals(expectedBoundary, platform.scheduledBoundaryAlarmWallMs)

                // Disabling sleep schedule cancels the boundary alarm; disabling idle sleep cancels idle alarm too.
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        sleepScheduleEnabled = false,
                        idleSleepMinutes = 0,
                    )
                awaitCondition {
                    platform.scheduledBoundaryAlarmWallMs == null &&
                        platform.scheduledIdleAlarmElapsedMs == null
                }
                assertTrue(platform.boundaryAlarmCancelCalls.get() >= 1)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `stale sleep alarm when service is stopped is ignored without starting services`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        idleSleepMinutes = 1,
                        sleepScheduleEnabled = true,
                    ),
                )
            val networksSource = FakeNetworksSource(listOf(network("stale-1")))
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = false)

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertFalse(controller.serviceRunning.value)

                controller.onSleepAlarmTriggered(SleepAlarmKind.Idle)
                controller.onSleepAlarmTriggered(SleepAlarmKind.ScheduleBoundary)

                assertFalse(controller.serviceRunning.value)
                assertFalse(controller.isSleeping.value)
                assertEquals(0, platform.fgStartCalls.get())
                assertEquals(0, platform.vpnStartTunCalls.get())
                assertEquals(0, platform.idleAlarmScheduleCalls.get())
                assertEquals(0, platform.boundaryAlarmScheduleCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `locked screen on while sleeping does not wake VPN until user unlocks`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("sleep-net"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Transition into standby sleep.
                sleepMonitor.emitScreenOff()
                elapsedMs.set(1_000L + 120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)
                assertTrue(controller.runningConfigsSnapshot().isEmpty())

                val runCallsBefore = bridge.runCalls.get()
                val connectivityStartsBefore = connectivity.startCalls.get()
                val trafficBefore = engine.lastActiveTrafficAtMs.value

                // Brief lock-screen wake (keyguard locked) must NOT wake VPN or touch traffic/connectivity.
                elapsedMs.addAndGet(5_000L)
                sleepMonitor.emitScreenOn(keyguardLocked = true)
                delay(100L)

                assertTrue("Controller must remain sleeping on locked screen-on", controller.isSleeping.value)
                assertEquals(runCallsBefore, bridge.runCalls.get())
                assertEquals(connectivityStartsBefore, connectivity.startCalls.get())
                assertEquals(trafficBefore, engine.lastActiveTrafficAtMs.value)

                // Screen turns back off without unlocking -> cancels discovery burst and stays asleep.
                val cancelsBefore = connectivity.cancelDiscoveryBurstCalls.get()
                sleepMonitor.emitScreenOff()
                delay(50L)
                assertTrue(controller.isSleeping.value)
                assertEquals(cancelsBefore + 1, connectivity.cancelDiscoveryBurstCalls.get())

                // User unlocks device (ACTION_USER_PRESENT) -> immediately exits sleep.
                elapsedMs.addAndGet(5_000L)
                sleepMonitor.emitUserPresent()
                awaitCondition {
                    !controller.isSleeping.value &&
                        controller.runningConfigsSnapshot().keys == setOf("sleep-net")
                }

                assertFalse(controller.isSleeping.value)
                assertEquals(connectivityStartsBefore + 1, connectivity.startCalls.get())
                assertEquals(elapsedMs.get(), engine.lastActiveTrafficAtMs.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `no-keyguard screen on wakes sleeping VPN immediately without waiting for user present`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("nokeyguard-net"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                sleepMonitor.emitScreenOff()
                elapsedMs.set(1_000L + 120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)

                // Device has no lock screen (keyguardLocked == false) -> ACTION_SCREEN_ON wakes immediately.
                sleepMonitor.emitScreenOn(keyguardLocked = false)
                awaitCondition {
                    !controller.isSleeping.value &&
                        controller.runningConfigsSnapshot().keys == setOf("nokeyguard-net")
                }

                assertFalse(controller.isSleeping.value)
                assertEquals(setOf("nokeyguard-net"), controller.runningConfigsSnapshot().keys)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `locked screen on and off during idle countdown does not cancel or reset countdown`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("countdown-net"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)
                val initialTrafficAtMs = engine.lastActiveTrafficAtMs.value

                // Screen turns off and 30s of the 60s idle countdown elapse.
                sleepMonitor.emitScreenOff()
                elapsedMs.addAndGet(30_000L)

                // Brief locked notification wake followed by screen off.
                sleepMonitor.emitScreenOn(keyguardLocked = true)
                delay(30L)
                assertFalse(controller.isSleeping.value)
                assertEquals(initialTrafficAtMs, engine.lastActiveTrafficAtMs.value)

                elapsedMs.addAndGet(5_000L)
                sleepMonitor.emitScreenOff()
                delay(30L)
                assertFalse(controller.isSleeping.value)
                assertEquals(initialTrafficAtMs, engine.lastActiveTrafficAtMs.value)

                // Advance only the remaining 25s (total 60s from original baseline, NOT 60s from the locked wake).
                elapsedMs.addAndGet(25_000L)
                controller.enterSleep()
                assertTrue(
                    "Idle countdown must complete without being reset by locked screen-on/off",
                    controller.isSleeping.value,
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `onAppForeground and charging exemption wake sleeping VPN even while keyguard is locked`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = true,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("bypass-net"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // 1. Sleep while locked, then wake via onAppForeground() bypass.
                sleepMonitor.emitScreenOff()
                elapsedMs.set(1_000L + 120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)

                controller.onAppForeground()
                awaitCondition {
                    !controller.isSleeping.value &&
                        controller.runningConfigsSnapshot().keys == setOf("bypass-net")
                }
                assertFalse(controller.isSleeping.value)

                // 2. Sleep again while locked, then wake via charging exemption.
                sleepMonitor.emitScreenOff()
                elapsedMs.addAndGet(120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)

                sleepMonitor.emitChargingChanged(true)
                awaitCondition {
                    !controller.isSleeping.value &&
                        controller.runningConfigsSnapshot().keys == setOf("bypass-net")
                }
                assertFalse(controller.isSleeping.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `caller thread never invokes alarm or multicast release IPCs and sleepAlarmLock is never held across alarm IPCs`() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "vpn-sleep-nonblocking-io")
                }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val wallClockMs = AtomicLong(wallClockAt(hour = 22, minute = 50))
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = ioDispatcher,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        sleepScheduleEnabled = true,
                        sleepScheduleStartMinutes = 23 * 60,
                        sleepScheduleEndMinutes = 7 * 60,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("nonblock-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs, wallClockMs = wallClockMs)
            val ipcThreads = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val lockViolations = Collections.synchronizedList(mutableListOf<String>())
            lateinit var controller: VpnController

            fun recordAlarmIpc(op: String) {
                ipcThreads.add(op to Thread.currentThread().name)
                if (Thread.holdsLock(controller.sleepAlarmLock)) {
                    lockViolations.add(op)
                }
            }

            platform.onScheduleIdleAlarm = { recordAlarmIpc("scheduleIdleSleepAlarm") }
            platform.onCancelIdleAlarm = { recordAlarmIpc("cancelIdleSleepAlarm") }
            platform.onScheduleBoundaryAlarm = { recordAlarmIpc("scheduleBoundaryAlarm") }
            platform.onCancelBoundaryAlarm = { recordAlarmIpc("cancelBoundaryAlarm") }

            val multicastHeld = AtomicBoolean(false)
            val multicastLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean get() = multicastHeld.get()

                    override fun acquire() {
                        multicastHeld.set(true)
                    }

                    override fun release() {
                        ipcThreads.add("MulticastLock.release" to Thread.currentThread().name)
                        multicastHeld.set(false)
                    }
                }
            val connectivityBridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun registerNetworkCallback(callback: android.net.ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: android.net.ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = multicastLock
                }

            lateinit var sleepMonitor: FakeScreenSleepMonitor
            controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { scope, onChanged ->
                        NetworkConnectivityMonitor(
                            scope = scope,
                            onPhysicalNetworkChanged = onChanged,
                            bridge = connectivityBridge,
                        )
                    },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = ioDispatcher,
                )

            fun drainIo() {
                repeat(4) {
                    ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                }
            }

            try {
                drainIo()
                assertTrue(controller.startService(networks).isSuccess)
                drainIo()

                // Trigger an active Wi-Fi discovery burst so screen-off invokes MulticastLock.release.
                controller.connectivityMonitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)
                controller.onAppForeground()
                drainIo()
                assertTrue(multicastHeld.get())

                // Screen off inside schedule window -> cancels discovery burst and schedules idle & boundary alarms.
                wallClockMs.set(wallClockAt(hour = 23, minute = 10))
                sleepMonitor.emitScreenOff()
                awaitCondition {
                    !multicastHeld.get() &&
                        platform.scheduledIdleAlarmElapsedMs != null &&
                        platform.scheduledBoundaryAlarmWallMs != null
                }

                // Enter sleep on IO (as triggered by SleepAlarmReceiver / evaluateScreenSleepState),
                // then wake via onAppForeground() on caller thread -> must not invoke alarm IPC on caller thread.
                elapsedMs.addAndGet(600_000L)
                kotlinx.coroutines.withContext(ioDispatcher) { controller.enterSleep() }
                assertTrue(controller.isSleeping.value)
                controller.onAppForeground()
                awaitCondition { !controller.isSleeping.value }

                // Re-arm idle alarm, then stopService -> must clear deadline immediately and cancel on IO.
                sleepMonitor.emitScreenOff()
                awaitCondition { platform.scheduledIdleAlarmElapsedMs != null }
                controller.stopService()
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())
                awaitCondition {
                    platform.scheduledIdleAlarmElapsedMs == null &&
                        platform.scheduledBoundaryAlarmWallMs == null
                }
                drainIo()

                val callerThreadIpcs = synchronized(ipcThreads) { ipcThreads.filter { it.second == callerThread } }
                assertEquals(
                    "Expected zero IPCs on caller thread, found: $callerThreadIpcs",
                    emptyList<Pair<String, String>>(),
                    callerThreadIpcs,
                )
                assertEquals("Expected sleepAlarmLock never held during alarm IPCs: $lockViolations", emptyList<String>(), lockViolations)
                assertTrue(platform.idleAlarmScheduleCalls.get() >= 2)
                assertTrue(platform.idleAlarmCancelCalls.get() >= 1)
                assertTrue(platform.boundaryAlarmScheduleCalls.get() >= 1)
                assertTrue(platform.boundaryAlarmCancelCalls.get() >= 1)
            } finally {
                controller.shutdown()
                engine.shutdown()
                ioExecutor.shutdownNow()
            }
        }

    @Test
    fun `blocked background alarm IPC does not stall startService, stopService, or onAppForeground on caller thread`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val wallClockMs = AtomicLong(wallClockAt(hour = 22, minute = 50))
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        sleepScheduleEnabled = true,
                        sleepScheduleStartMinutes = 23 * 60,
                        sleepScheduleEndMinutes = 7 * 60,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("blocked-ipc-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs, wallClockMs = wallClockMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val ipcEntered = CountDownLatch(1)
            val allowIpcFinish = CountDownLatch(1)
            val blockNextBoundarySchedule = AtomicBoolean(false)
            val lockHeldDuringBlockedIpc = AtomicBoolean(false)
            lateinit var controller: VpnController

            platform.onScheduleBoundaryAlarm = {
                if (blockNextBoundarySchedule.compareAndSet(true, false)) {
                    lockHeldDuringBlockedIpc.set(Thread.holdsLock(controller.sleepAlarmLock))
                    ipcEntered.countDown()
                    assertTrue(allowIpcFinish.await(5, TimeUnit.SECONDS))
                }
            }

            controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Block a background worker inside scheduleBoundaryAlarm.
                blockNextBoundarySchedule.set(true)
                wallClockMs.set(wallClockAt(hour = 23, minute = 10))
                sleepMonitor.emitScreenOff()
                assertTrue("Timed out waiting for background alarm IPC to enter", ipcEntered.await(5, TimeUnit.SECONDS))
                assertFalse("sleepAlarmLock must not be held during AlarmManager IPC", lockHeldDuringBlockedIpc.get())

                // While the background IPC is blocked, stopService, startService, and onAppForeground
                // must return immediately without waiting on sleepAlarmLock.
                val startNs = System.nanoTime()
                controller.stopService()
                assertFalse(controller.serviceRunning.value)
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())

                assertTrue(controller.startService(networks).isSuccess)
                assertTrue(controller.serviceRunning.value)

                controller.onAppForeground()
                val elapsedCallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                assertTrue("Expected main-thread lifecycle calls to return immediately, took ${elapsedCallMs}ms", elapsedCallMs < 1_000L)

                allowIpcFinish.countDown()
                awaitCondition { controller.runningConfigsSnapshot().keys == setOf("blocked-ipc-1") }
            } finally {
                allowIpcFinish.countDown()
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `rapid stop-then-start and screen-off-then-screen-on converge to latest alarm generation`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("gen-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val cancelEntered = CountDownLatch(1)
            val allowCancelFinish = CountDownLatch(1)
            val blockNextCancel = AtomicBoolean(false)
            platform.onCancelIdleAlarm = {
                if (blockNextCancel.compareAndSet(true, false)) {
                    cancelEntered.countDown()
                    assertTrue(allowCancelFinish.await(5, TimeUnit.SECONDS))
                }
            }

            val scheduleEntered = CountDownLatch(1)
            val allowScheduleFinish = CountDownLatch(1)
            val blockNextSchedule = AtomicBoolean(false)
            platform.onScheduleIdleAlarm = {
                if (blockNextSchedule.compareAndSet(true, false)) {
                    scheduleEntered.countDown()
                    assertTrue(allowScheduleFinish.await(5, TimeUnit.SECONDS))
                }
            }

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // 1. Rapid stop-then-start while stop's cancelIdleSleepAlarm IPC is in-flight.
                sleepMonitor.emitScreenOff()
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 310_000L }

                blockNextCancel.set(true)
                controller.stopService()
                assertTrue("Timed out waiting for stop cancel IPC", cancelEntered.await(5, TimeUnit.SECONDS))

                // Advance clock and restart immediately while stale stop cancel is still blocked.
                elapsedMs.set(110_000L)
                assertTrue(controller.startService(networks).isSuccess)
                allowCancelFinish.countDown()

                // New session (screen still off, traffic marked at 110_000 + 300_000 = 410_000) must win.
                awaitCondition {
                    platform.scheduledIdleAlarmElapsedMs == 410_000L &&
                        controller.idleSleepAlarmDeadlineSnapshot() == 410_000L
                }
                assertEquals(410_000L, platform.scheduledIdleAlarmElapsedMs)

                // 2. Rapid screen-off-then-screen-on while screen-off's schedule IPC is in-flight.
                sleepMonitor.emitUserPresent()
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == null }

                blockNextSchedule.set(true)
                sleepMonitor.emitScreenOff()
                assertTrue("Timed out waiting for screen-off schedule IPC", scheduleEntered.await(5, TimeUnit.SECONDS))

                sleepMonitor.emitUserPresent()
                allowScheduleFinish.countDown()

                // Latest screen-on generation must cancel the stale alarm scheduled while in-flight.
                awaitCondition {
                    platform.scheduledIdleAlarmElapsedMs == null &&
                        controller.idleSleepAlarmDeadlineSnapshot() == 0L
                }
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())
            } finally {
                allowCancelFinish.countDown()
                allowScheduleFinish.countDown()
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `onSleepAlarmTriggered awaits serialized evaluation and sleep transition completion before returning`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val networks = listOf(network("goasync-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val sleepFgEntered = CompletableDeferred<Unit>()
            val allowSleepFgFinish = CompletableDeferred<Unit>()
            val pauseSleepFg = AtomicBoolean(false)
            platform.onForegroundStart = {
                if (pauseSleepFg.compareAndSet(true, false)) {
                    sleepFgEntered.complete(Unit)
                    runBlocking { allowSleepFgFinish.await() }
                }
            }

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                sleepMonitor.emitScreenOff()
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 70_000L }

                elapsedMs.set(70_000L)
                pauseSleepFg.set(true)

                val triggerJob = async(Dispatchers.IO) { platform.fireIdleAlarm(controller) }
                withTimeout(2_000L) { sleepFgEntered.await() }

                // onSleepAlarmTriggered must remain suspended until enterSleep() finishes
                // so SleepAlarmReceiver holds goAsync() for the full transition.
                assertFalse(triggerJob.isCompleted)

                allowSleepFgFinish.complete(Unit)
                withTimeout(3_000L) { triggerJob.await() }

                assertTrue(controller.isSleeping.value)
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())
            } finally {
                if (!allowSleepFgFinish.isCompleted) allowSleepFgFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `screen-off recovery restarts preserve idle clock, skip fast polling, reach SleepNow, and cancel recovery jobs`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = testDispatcher,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 10,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val publicNet =
                SavedNetwork(
                    id = "pub-recover",
                    config =
                        NetworkConfig(
                            networkName = "pub-recover",
                            networkingMethod = NetworkingMethod.PublicServer,
                            listenerUrls = listOf("tcp://0.0.0.0:11010", "udp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                )
            val networksSource = FakeNetworksSource(listOf(publicNet))
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = testDispatcher,
                )
            try {
                runCurrent()
                // persistentMode = true enables autoRecoverMode immediately (same as boot/always-on or post-connect).
                val startDeferred = async { controller.startServiceWithNetworksAndAwait(listOf(publicNet)) }
                runCurrent()
                assertTrue(startDeferred.await().isSuccess)
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(1, bridge.runCalls.get())

                // Screen turns off and app is backgrounded: idle alarm armed for 10_000 + 600_000 = 610_000.
                engine.setForeground(false)
                sleepMonitor.emitScreenOff()
                runCurrent()
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Cycle 1: 10s watchdog timeout + 5s screen-off recovery backoff -> restart #1.
                elapsedMs.addAndGet(10_000L)
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(setOf("pub-recover"), controller.activeRecoveryJobsSnapshot())

                elapsedMs.addAndGet(5_000L)
                advanceTimeBy(5_000L)
                runCurrent()
                assertEquals(2, bridge.runCalls.get())
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Cycle 2: 10s watchdog timeout + 10s screen-off recovery backoff -> restart #2.
                elapsedMs.addAndGet(10_000L)
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(setOf("pub-recover"), controller.activeRecoveryJobsSnapshot())

                elapsedMs.addAndGet(10_000L)
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(3, bridge.runCalls.get())
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Cycle 3: 10s watchdog timeout puts recovery job into backoff (20s), then idle deadline arrives.
                elapsedMs.addAndGet(10_000L)
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(setOf("pub-recover"), controller.activeRecoveryJobsSnapshot())

                elapsedMs.set(610_000L)
                val decision =
                    computeSleepDecision(
                        serviceRunning = controller.serviceRunning.value,
                        screenInteractive = sleepMonitor.screenInteractive,
                        userUnlocked = sleepMonitor.userUnlocked,
                        keepAwakeWhileCharging = false,
                        isCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                        isWirelessDebugging = false,
                        idleSleepMinutes = 10,
                        lastActiveTrafficAtMs = engine.lastActiveTrafficAtMs.value,
                        nowElapsedMs = elapsedMs.get(),
                        sleepScheduleEnabled = false,
                        sleepScheduleStartMinutes = 23 * 60,
                        sleepScheduleEndMinutes = 7 * 60,
                        minuteOfDay = 0,
                    )
                assertEquals(SleepDecision.SleepNow, decision)

                val fireDeferred = async { platform.fireIdleAlarm(controller) }
                runCurrent()
                fireDeferred.await()

                assertTrue(controller.isSleeping.value)
                assertTrue(controller.activeRecoveryJobsSnapshot().isEmpty())
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(0L, controller.idleSleepAlarmDeadlineSnapshot())

                // Further time passing while asleep must not re-arm wakeup alarms or restart instances.
                val scheduleCallsAtSleep = platform.idleAlarmScheduleCalls.get()
                val runCallsAtSleep = bridge.runCalls.get()
                elapsedMs.addAndGet(600_000L)
                advanceTimeBy(600_000L)
                runCurrent()
                assertEquals(scheduleCallsAtSleep, platform.idleAlarmScheduleCalls.get())
                assertEquals(runCallsAtSleep, bridge.runCalls.get())
                assertNull(platform.scheduledIdleAlarmElapsedMs)
            } finally {
                controller.shutdown()
                engine.shutdown()
                runCurrent()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `exitSleep and user-initiated starts refresh lastActiveTrafficAtMs and reconnect normally`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = testDispatcher,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val netA = network("user-net-a")
            val netB = network("user-net-b")
            val networksSource = FakeNetworksSource(listOf(netA, netB))
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = testDispatcher,
                )
            try {
                runCurrent()

                // 1. User-initiated startService refreshes lastActiveTrafficAtMs.
                assertTrue(controller.startService(listOf(netA)).isSuccess)
                runCurrent()
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(setOf("user-net-a"), controller.runningConfigsSnapshot().keys)

                // 2. User-initiated startNetwork refreshes lastActiveTrafficAtMs and uses fast bootstrap.
                elapsedMs.set(50_000L)
                controller.startNetwork(netB)
                runCurrent()
                assertEquals(50_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(setOf("user-net-a", "user-net-b"), controller.runningConfigsSnapshot().keys)
                assertEquals(EasyTierEngine.FAST_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // 3. Screen off -> enter sleep after idleSleepMinutes.
                sleepMonitor.emitScreenOff()
                runCurrent()
                elapsedMs.set(50_000L + 300_000L)
                val fireDeferred = async { platform.fireIdleAlarm(controller) }
                runCurrent()
                fireDeferred.await()
                assertTrue(controller.isSleeping.value)

                // 4. Wakeup via exitSleep refreshes lastActiveTrafficAtMs and restarts enabled networks.
                elapsedMs.set(500_000L)
                sleepMonitor.emitUserPresent()
                runCurrent()
                assertFalse(controller.isSleeping.value)
                assertEquals(500_000L, engine.lastActiveTrafficAtMs.value)
                assertEquals(setOf("user-net-a", "user-net-b"), controller.runningConfigsSnapshot().keys)
                assertTrue(engine.states.value["user-net-a"] is InstanceState.Running)
                assertTrue(engine.states.value["user-net-b"] is InstanceState.Running)
            } finally {
                controller.shutdown()
                engine.shutdown()
                runCurrent()
            }
        }

    @Test
    fun `default settings enter idle sleep on battery even when wireless debugging is enabled`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                    ),
                )
            val networks = listOf(network("adb-default-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).apply {
                            isWirelessDebugging = true
                        }.also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Screen turns off while wireless debugging is enabled on battery:
                // default idleSleepMinutes (10 min) schedules normally.
                sleepMonitor.emitScreenOff()
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 10_000L + 10 * 60_000L }

                elapsedMs.set(10_000L + 10 * 60_000L)
                platform.fireIdleAlarm(controller)

                awaitCondition { controller.isSleeping.value }
                assertTrue(controller.isSleeping.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `explicit keepAwakeOnWirelessDebugging holds awake and refreshes baseline when wireless debugging turns off`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        keepAwakeOnWirelessDebugging = true,
                    ),
                )
            val networks = listOf(network("adb-optin-1"))
            val networksSource = FakeNetworksSource(networks)
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).apply {
                            isWirelessDebugging = true
                        }.also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(networks).isSuccess)

                // Screen turns off while wireless debugging keep-awake is explicitly enabled:
                // stays awake and does not arm idle sleep alarm.
                sleepMonitor.emitScreenOff()
                delay(100L)
                assertFalse(controller.isSleeping.value)
                assertNull(platform.scheduledIdleAlarmElapsedMs)

                // Advance well past idleSleepMinutes while wireless debugging remains enabled.
                val turnedOffAtMs = 10_000L + 20 * 60_000L
                elapsedMs.set(turnedOffAtMs)
                sleepMonitor.emitWirelessDebuggingChanged(false)

                // Turning off wireless debugging refreshes countdown baseline to wait full 5 minutes.
                val expectedDeadlineMs = turnedOffAtMs + 5 * 60_000L
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == expectedDeadlineMs }
                assertFalse(controller.isSleeping.value)

                elapsedMs.set(expectedDeadlineMs)
                platform.fireIdleAlarm(controller)

                awaitCondition { controller.isSleeping.value }
                assertTrue(controller.isSleeping.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `onSleepAlarmTriggered Idle refreshes engine traffic counters before evaluating sleep decision`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val elapsedMs = AtomicLong(10_000L)
            val initialPayload =
                """
                {
                  "map": {
                    "alarm-net": {
                      "my_node_info": {"virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24}},
                      "peers": [
                        {
                          "peer_id": 10,
                          "conns": [
                            {"stats": {"rx_bytes": "1024", "tx_bytes": "1024", "latency_us": "15000"}}
                          ]
                        }
                      ],
                      "running": true
                    }
                  }
                }
                """.trimIndent()
            // 5 MB transfer well above linear keepalive budget over 5 minutes (~384 KB for 1 peer).
            val activeTrafficPayload = initialPayload.replace("\"1024\"", "\"5242880\"")
            // Tiny keepalive-only delta (+2048 bytes over 5 minutes, well below noise budget).
            val keepaliveOnlyPayload = activeTrafficPayload.replace("\"5242880\"", "\"5244928\"")
            var currentPayload = initialPayload
            val collectCalls = AtomicInteger(0)
            val bridge =
                CountingNativeBridge(
                    infoJsonProvider = {
                        collectCalls.incrementAndGet()
                        currentPayload
                    },
                )
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = testDispatcher,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 5,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val net = network("alarm-net")
            val networksSource = FakeNetworksSource(listOf(net))
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = testDispatcher,
                )
            try {
                runCurrent()
                val startDeferred = async { controller.startServiceWithNetworksAndAwait(listOf(net)) }
                runCurrent()
                assertTrue(startDeferred.await().isSuccess)

                // Establish settled state + baseline traffic sample.
                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.pollOnce()
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)

                // Screen off arms idle sleep alarm for 10_000 + 300_000 = 310_000.
                sleepMonitor.emitScreenOff()
                runCurrent()
                assertEquals(310_000L, platform.scheduledIdleAlarmElapsedMs)

                // Simulate active transfer happening while background polling was backed off;
                // engine.lastActiveTrafficAtMs is still stale at 10_000 until the alarm triggers on-demand poll.
                currentPayload = activeTrafficPayload
                elapsedMs.set(310_000L)
                val callsBeforeActiveAlarm = collectCalls.get()

                val activeAlarmDeferred = async { platform.fireIdleAlarm(controller) }
                runCurrent()
                activeAlarmDeferred.await()

                assertTrue(
                    "onSleepAlarmTriggered(Idle) must invoke on-demand engine poll",
                    collectCalls.get() > callsBeforeActiveAlarm,
                )
                assertEquals(310_000L, engine.lastActiveTrafficAtMs.value)
                assertFalse("Active traffic discovered on alarm must keep controller awake", controller.isSleeping.value)
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Next 5 minutes have only tiny keepalive bytes: alarm poll must NOT extend idle clock and must sleep.
                currentPayload = keepaliveOnlyPayload
                elapsedMs.set(610_000L)
                val callsBeforeIdleAlarm = collectCalls.get()

                val idleAlarmDeferred = async { platform.fireIdleAlarm(controller) }
                runCurrent()
                idleAlarmDeferred.await()

                assertTrue(collectCalls.get() > callsBeforeIdleAlarm)
                assertEquals(310_000L, engine.lastActiveTrafficAtMs.value)
                assertTrue("Keepalive-only traffic must allow controller to enter sleep", controller.isSleeping.value)
            } finally {
                controller.shutdown()
                engine.shutdown()
                runCurrent()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `VpnController forwards screen off and screen on transitions to EasyTierEngine`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val elapsedMs = AtomicLong(10_000L)
            val settledPayload =
                """
                {
                  "map": {
                    "screen-net": {
                      "my_node_info": {"virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24}},
                      "running": true
                    }
                  }
                }
                """.trimIndent()
            val bridge = CountingNativeBridge(infoJsonProvider = { settledPayload })
            val pollWakes = AtomicInteger(0)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = testDispatcher,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 0,
                    ),
                )
            val net = network("screen-net")
            val networksSource = FakeNetworksSource(listOf(net))
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = testDispatcher,
                )
            try {
                runCurrent()
                val startDeferred = async { controller.startServiceWithNetworksAndAwait(listOf(net)) }
                runCurrent()
                assertTrue(startDeferred.await().isSuccess)

                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.pollOnce()

                // Forward ACTION_SCREEN_OFF from ScreenSleepMonitor -> EasyTierEngine.
                sleepMonitor.emitScreenOff()
                runCurrent()

                // Advance settled backoff to step 3 -> reaches 300s screen-off interval.
                elapsedMs.set(40_000L)
                engine.pollOnce()
                elapsedMs.set(70_000L)
                engine.pollOnce()
                elapsedMs.set(130_000L)
                engine.pollOnce()
                assertEquals(EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Forward ACTION_SCREEN_ON from ScreenSleepMonitor -> EasyTierEngine wakes and resets to 30s.
                val wakesBeforeScreenOn = pollWakes.get()
                sleepMonitor.emitScreenOn(keyguardLocked = true)
                runCurrent()
                assertTrue(pollWakes.get() > wakesBeforeScreenOn)
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                controller.shutdown()
                engine.shutdown()
                runCurrent()
            }
        }

    @Test
    fun `enterSleep and exitSleep release startMutex before cancelIdleSleepAlarm and connectivityMonitor start`() =
        runBlocking {
            val bridge = CountingNativeBridge()
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                        keepAwakeWhileCharging = false,
                        keepAwakeOnWirelessDebugging = false,
                    ),
                )
            val net = network("sleep-unlocked")
            val networksSource = FakeNetworksSource(listOf(net))
            val platform = FakePlatformBridge(elapsedMs = elapsedMs)
            val connectivity = FakeConnectivityMonitor()
            lateinit var sleepMonitor: FakeScreenSleepMonitor

            val cancelIdleEntered = CompletableDeferred<Unit>()
            val allowCancelIdleFinish = CompletableDeferred<Unit>()
            val blockNextCancelIdle = AtomicBoolean(false)
            platform.onCancelIdleAlarm = {
                if (blockNextCancelIdle.compareAndSet(true, false)) {
                    cancelIdleEntered.complete(Unit)
                    runBlocking { allowCancelIdleFinish.await() }
                }
            }

            val connStartEntered = CompletableDeferred<Unit>()
            val allowConnStartFinish = CompletableDeferred<Unit>()
            val blockNextConnStart = AtomicBoolean(false)
            connectivity.onStart = {
                if (blockNextConnStart.compareAndSet(true, false)) {
                    connStartEntered.complete(Unit)
                    runBlocking { allowConnStartFinish.await() }
                }
            }

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivity },
                    screenSleepMonitorFactory = { onChanged ->
                        FakeScreenSleepMonitor(
                            initialInteractive = true,
                            onStateChanged = onChanged,
                        ).also { sleepMonitor = it }
                    },
                    dispatcher = Dispatchers.IO,
                )
            try {
                delay(50L)
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(net)).isSuccess)

                // Turn screen off so idle alarm becomes armed on the platform.
                sleepMonitor.emitScreenOff()
                awaitCondition { platform.idleAlarmScheduleCalls.get() >= 1 }

                // Advance past idleSleepMinutes and block cancelIdleSleepAlarm during enterSleep().
                elapsedMs.addAndGet(90_000L)
                blockNextCancelIdle.set(true)
                val enterJob = async(Dispatchers.IO) { controller.enterSleep() }
                withTimeout(2_000L) { cancelIdleEntered.await() }
                awaitStartMutexUnlocked(
                    controller,
                    "startMutex must be released before cancelIdleSleepAlarm() in enterSleep()",
                )
                assertTrue(controller.isSleeping.value)

                allowCancelIdleFinish.complete(Unit)
                withTimeout(2_000L) { enterJob.await() }
                assertTrue(controller.isSleeping.value)

                // Block connectivityMonitor.start() during exitSleep() and verify startMutex is unlocked.
                blockNextConnStart.set(true)
                val exitJob = async(Dispatchers.IO) { controller.exitSleep() }
                withTimeout(2_000L) { connStartEntered.await() }
                awaitStartMutexUnlocked(
                    controller,
                    "startMutex must be released before connectivityMonitor.start() in exitSleep()",
                )
                assertFalse(controller.isSleeping.value)

                allowConnStartFinish.complete(Unit)
                withTimeout(2_000L) { exitJob.await() }
                assertFalse(controller.isSleeping.value)
                assertEquals(setOf("sleep-unlocked"), controller.runningConfigsSnapshot().keys)
            } finally {
                if (!allowCancelIdleFinish.isCompleted) allowCancelIdleFinish.complete(Unit)
                if (!allowConnStartFinish.isCompleted) allowConnStartFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    private suspend fun awaitStartMutexUnlocked(
        controller: VpnController,
        message: String,
        timeoutMs: Long = 2_000L,
    ) {
        val unlocked =
            withTimeoutOrNull(timeoutMs) {
                while (controller.isStartMutexLocked()) {
                    delay(5L)
                }
                true
            } ?: false
        assertTrue(message, unlocked)
    }
}
