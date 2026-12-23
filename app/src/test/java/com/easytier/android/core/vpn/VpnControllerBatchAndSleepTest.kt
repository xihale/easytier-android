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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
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

        override fun querySnapshot(): NetworkConnectivityMonitor.ConnectivitySnapshot =
            NetworkConnectivityMonitor.ConnectivitySnapshot(
                hasPhysicalNetwork = _hasPhysicalNetwork.value,
                hasValidatedInternet = _hasPhysicalNetwork.value,
            )

        override fun start() {
            startCalls.incrementAndGet()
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

        override fun prepareVpn(): Intent? = null

        override fun startVpnTun(spec: TunSpec) {
            vpnStartTunCalls.incrementAndGet()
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
            scheduledIdleAlarmElapsedMs = triggerAtElapsedMs
            idleAlarmScheduleCalls.incrementAndGet()
        }

        override fun cancelIdleSleepAlarm() {
            scheduledIdleAlarmElapsedMs = null
            idleAlarmCancelCalls.incrementAndGet()
        }

        override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) {
            scheduledBoundaryAlarmWallMs = triggerAtWallClockMs
            boundaryAlarmScheduleCalls.incrementAndGet()
        }

        override fun cancelBoundaryAlarm() {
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

        override fun collectNetworkInfos(maxLength: Int): String? = null

        override fun getLastError(): String = "simulated error for $failingName"
    }

    private fun network(
        name: String,
        enabled: Boolean = true,
    ) = SavedNetwork(
        id = name,
        config =
            NetworkConfig(
                networkName = name,
                networkingMethod = NetworkingMethod.Standalone,
                listenerUrls = listOf("tcp://0.0.0.0:11010", "udp://0.0.0.0:11010"),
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
            val fourNetworks = (1..4).map { network("net-$it") }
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
                assertTrue("0.0.0.0/0" in specWithExit.routes)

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
                assertFalse("0.0.0.0/0" in specCleared.routes)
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

                // Hold startMutex via an in-flight single-network start so startServiceAsync's
                // coroutine cannot immediately run evaluateScreenSleepState().
                blockNextRun.set(true)
                controller.startNetwork(network("sched-2"))
                withTimeout(2_000L) { runEntered.await() }
                assertTrue(controller.isStartMutexLocked())

                // Restarting the service must immediately clear sleepScheduleDeadlineMs and sleepScheduleKey.
                assertTrue(controller.startService(networks).isSuccess)
                assertEquals(0L to null, controller.sleepScheduleSnapshot())

                // Release startMutex and verify the restarted service schedules a fresh boundary.
                allowRunFinish.complete(Unit)
                awaitCondition {
                    val (deadline, key) = controller.sleepScheduleSnapshot()
                    deadline > 0L && key == (23 * 60 to 7 * 60)
                }
            } finally {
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
            val initialBatch = listOf(network("net-1"), network("net-2"))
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
                controller.startNetwork(network("net-3"))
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
                assertEquals(610_000L, platform.scheduledIdleAlarmElapsedMs)

                // Shrinking idleSleepMinutes to 2m must reschedule to the earlier deadline (130_000).
                settingsSource.state.value = settingsSource.state.value.copy(idleSleepMinutes = 2)
                awaitCondition { platform.scheduledIdleAlarmElapsedMs == 130_000L }

                // Transitioning to Awake (screen on) cancels the idle alarm.
                sleepMonitor.screenInteractive = true
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                assertNull(platform.scheduledIdleAlarmElapsedMs)
                assertEquals(1, platform.idleAlarmCancelCalls.get())

                // Arm again and stop service -> resetServiceStateInMemory cancels the idle alarm immediately.
                sleepMonitor.screenInteractive = false
                onSleepMonitorChanged?.invoke(sleepMonitor.currentSnapshot())
                assertEquals(130_000L, platform.scheduledIdleAlarmElapsedMs)

                controller.stopService()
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
                assertEquals(
                    wallClockAt(hour = 7, minute = 0, dayOffset = 2),
                    platform.scheduledBoundaryAlarmWallMs,
                )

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
}
