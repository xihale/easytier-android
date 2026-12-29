package com.easytier.android.core.vpn

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class VpnControllerLifecycleTest {
    private data class IpcEvent(
        val op: String,
        val threadName: String,
    )

    private class TestHarness(
        initialOnline: Boolean = true,
    ) {
        val callerThreadName: String = Thread.currentThread().name
        val ioThreadName = "vpn-lifecycle-test-io"
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, ioThreadName)
            }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        val events: MutableList<IpcEvent> = Collections.synchronizedList(mutableListOf())
        val online = AtomicBoolean(initialOnline)
        val multicastHeld = AtomicBoolean(false)
        val stopTunCount = AtomicInteger(0)
        val stopForegroundCount = AtomicInteger(0)
        val stopAllEngineCount = AtomicInteger(0)
        val sleepStartCount = AtomicInteger(0)
        val sleepStopCount = AtomicInteger(0)
        val desiredRunningHistory: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

        val settingsFlow = MutableStateFlow(AppSettings())
        val networksFlow = MutableStateFlow<List<SavedNetwork>>(emptyList())

        val sleepMonitor =
            object : ScreenSleepController {
                @Volatile
                override var isStarted: Boolean = false
                    private set

                override val screenInteractive: Boolean = true

                override fun start() {
                    events.add(IpcEvent("sleep.start", Thread.currentThread().name))
                    isStarted = true
                    sleepStartCount.incrementAndGet()
                }

                override fun stop() {
                    events.add(IpcEvent("sleep.stop", Thread.currentThread().name))
                    isStarted = false
                    sleepStopCount.incrementAndGet()
                }

                override fun currentSnapshot() =
                    ScreenSleepSnapshot(
                        screenInteractive = true,
                        isCharging = false,
                        isWirelessDebugging = false,
                    )

                override fun refresh() = currentSnapshot()
            }

        val connectivityBridge =
            object : NetworkConnectivityMonitor.SystemBridge {
                private val lock =
                    object : NetworkConnectivityMonitor.MulticastLockHandle {
                        override val isHeld: Boolean get() = multicastHeld.get()

                        override fun acquire() {
                            events.add(IpcEvent("multicast.acquire", Thread.currentThread().name))
                            multicastHeld.set(true)
                        }

                        override fun release() {
                            events.add(IpcEvent("multicast.release", Thread.currentThread().name))
                            multicastHeld.set(false)
                        }
                    }

                override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
                    events.add(IpcEvent("connectivity.query", Thread.currentThread().name))
                    val isOnline = online.get()
                    return NetworkConnectivityMonitor.ConnectivitySnapshot(
                        hasPhysicalNetwork = isOnline,
                        hasValidatedInternet = isOnline,
                    )
                }

                override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                    events.add(IpcEvent("connectivity.register", Thread.currentThread().name))
                }

                override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                    events.add(IpcEvent("connectivity.unregister", Thread.currentThread().name))
                }

                override fun isScreenInteractive(): Boolean {
                    events.add(IpcEvent("power.isInteractive", Thread.currentThread().name))
                    return true
                }

                override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
            }

        val serviceActions =
            object : VpnServiceActions {
                override fun startVpn(
                    context: Context,
                    spec: TunSpec,
                ) {
                    events.add(IpcEvent("service.startVpn", Thread.currentThread().name))
                }

                override fun stopTun(context: Context) {
                    events.add(IpcEvent("service.stopTun", Thread.currentThread().name))
                    stopTunCount.incrementAndGet()
                }

                override fun startForeground(
                    context: Context,
                    text: String,
                ) {
                    events.add(IpcEvent("service.startForeground", Thread.currentThread().name))
                }

                override fun stopForeground(context: Context) {
                    events.add(IpcEvent("service.stopForeground", Thread.currentThread().name))
                    stopForegroundCount.incrementAndGet()
                }
            }

        val controller: VpnController =
            VpnController(
                context = ContextWrapper(null),
                engine = EasyTierEngine(null),
                settingsFlow = settingsFlow,
                networksFlow = networksFlow,
                setServiceDesiredRunning = { desired -> desiredRunningHistory.add(desired) },
                ioDispatcher = ioDispatcher,
                connectivityBridge = connectivityBridge,
                sleepMonitorFactory = { _, _ -> sleepMonitor },
                serviceActions = serviceActions,
                startEngineInstance = { _, _ -> Result.success(Unit) },
                stopEngineInstance = {},
                stopAllEngineInstances = {
                    events.add(IpcEvent("engine.stopAll", Thread.currentThread().name))
                    stopAllEngineCount.incrementAndGet()
                },
                stringProvider = { resId ->
                    when (resId) {
                        R.string.error_no_network -> "error_no_network"
                        R.string.error_no_enabled_networks -> "error_no_enabled_networks"
                        R.string.vpn_state_starting -> "vpn_state_starting"
                        else -> "res_$resId"
                    }
                },
            )

        fun drainIo() {
            // Submit twice to cover coroutines resumed on the same single-thread executor.
            repeat(3) {
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
            }
        }

        fun assertZeroCallerThreadIpcs() {
            val callerIpcs =
                synchronized(events) {
                    events.filter { it.threadName == callerThreadName }
                }
            assertEquals("Expected 0 IPCs on caller thread, found: $callerIpcs", emptyList<IpcEvent>(), callerIpcs)
        }

        fun close() {
            controller.shutdown()
            runCatching { drainIo() }
            ioExecutor.shutdownNow()
        }
    }

    private fun sampleNetwork(name: String = "mesh-1"): SavedNetwork =
        SavedNetwork(
            id = name,
            enabled = true,
            config =
                NetworkConfig(
                    networkName = name,
                    networkingMethod = NetworkingMethod.PublicServer,
                ),
        )

    @Test
    fun `start, foreground resume, stop, external stop, and shutdown run all IPCs on IO and stop services once`() {
        val harness = TestHarness()
        try {
            // Cold start must not run any IPCs on the caller thread.
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()

            // Start VPN
            val startResult = harness.controller.startService(listOf(sampleNetwork()))
            assertTrue(startResult.isSuccess)
            assertTrue(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()

            assertTrue(harness.sleepMonitor.isStarted)
            assertTrue(harness.controller.connectivityMonitor.isMonitoring)

            // Foreground resume
            harness.controller.connectivityMonitor.putActiveNetworkForTest("wifi-1", isWifi = true)
            harness.controller.onAppForeground()
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()
            assertTrue(harness.multicastHeld.get())

            // Stop VPN: stopTun and stopForeground must each be called once (2 total, not 4).
            harness.controller.stopService()
            assertFalse(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()

            assertEquals(1, harness.stopTunCount.get())
            assertEquals(1, harness.stopForegroundCount.get())
            assertEquals(1, harness.stopAllEngineCount.get())
            assertFalse(harness.sleepMonitor.isStarted)
            assertFalse(harness.controller.connectivityMonitor.isMonitoring)

            // Start again then stop externally
            assertTrue(harness.controller.startService(listOf(sampleNetwork())).isSuccess)
            harness.drainIo()
            harness.controller.onStoppedExternally()
            assertFalse(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()

            assertEquals(2, harness.stopTunCount.get())
            assertEquals(2, harness.stopForegroundCount.get())
            assertEquals(2, harness.stopAllEngineCount.get())
            assertFalse(harness.sleepMonitor.isStarted)
            assertFalse(harness.controller.connectivityMonitor.isMonitoring)

            // Start again then shutdown
            assertTrue(harness.controller.startService(listOf(sampleNetwork())).isSuccess)
            harness.drainIo()
            harness.controller.shutdown()
            assertFalse(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()
            harness.drainIo()

            assertEquals(3, harness.stopTunCount.get())
            assertEquals(3, harness.stopForegroundCount.get())
            assertEquals(3, harness.stopAllEngineCount.get())

            // Verify every recorded IPC ran on the IO dispatcher thread.
            val nonIoEvents =
                synchronized(harness.events) {
                    harness.events.filter { !it.threadName.startsWith(harness.ioThreadName) }
                }
            assertEquals("All IPCs must run on IO dispatcher, found: $nonIoEvents", emptyList<IpcEvent>(), nonIoEvents)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `startService re-verifies connectivity on IO and rolls back when offline`() {
        val harness = TestHarness()
        try {
            harness.drainIo()
            // Cached flag is true, then device goes offline before startService runs IO verification.
            assertTrue(harness.controller.isNetworkAvailable.value)
            harness.online.set(false)

            val result = harness.controller.startService(listOf(sampleNetwork()))
            assertTrue(result.isSuccess)
            harness.assertZeroCallerThreadIpcs()

            harness.drainIo()
            assertFalse(harness.controller.serviceRunning.value)
            assertFalse(harness.sleepMonitor.isStarted)
            assertFalse(harness.controller.connectivityMonitor.isMonitoring)
            assertEquals(0, harness.sleepStartCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `rapid start immediately followed by stop leaves serviceRunning false with no leaked monitors`() {
        val harness = TestHarness()
        try {
            harness.drainIo()

            val blockIo = CountDownLatch(1)
            val ioBlocked = CountDownLatch(1)
            harness.ioExecutor.submit {
                ioBlocked.countDown()
                blockIo.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioBlocked.await(5, TimeUnit.SECONDS))

            assertTrue(harness.controller.startService(listOf(sampleNetwork())).isSuccess)
            harness.controller.stopService()
            assertFalse(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()

            blockIo.countDown()
            harness.drainIo()

            assertFalse(harness.controller.serviceRunning.value)
            assertFalse(harness.sleepMonitor.isStarted)
            assertFalse(harness.controller.connectivityMonitor.isMonitoring)
            assertEquals(0, harness.sleepStartCount.get())
            assertEquals(1, harness.stopTunCount.get())
            assertEquals(1, harness.stopForegroundCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `rapid stop immediately followed by start keeps serviceRunning true without stale teardown`() {
        val harness = TestHarness()
        try {
            harness.drainIo()
            assertTrue(harness.controller.startService(listOf(sampleNetwork())).isSuccess)
            harness.drainIo()
            assertTrue(harness.controller.serviceRunning.value)
            assertTrue(harness.sleepMonitor.isStarted)
            assertTrue(harness.controller.connectivityMonitor.isMonitoring)

            val blockIo = CountDownLatch(1)
            val ioBlocked = CountDownLatch(1)
            harness.ioExecutor.submit {
                ioBlocked.countDown()
                blockIo.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioBlocked.await(5, TimeUnit.SECONDS))

            harness.controller.stopService()
            assertTrue(harness.controller.startService(listOf(sampleNetwork())).isSuccess)
            assertTrue(harness.controller.serviceRunning.value)
            harness.assertZeroCallerThreadIpcs()

            blockIo.countDown()
            harness.drainIo()

            assertTrue(harness.controller.serviceRunning.value)
            assertTrue(harness.sleepMonitor.isStarted)
            assertTrue(harness.controller.connectivityMonitor.isMonitoring)
            assertEquals(0, harness.stopTunCount.get())
            assertEquals(0, harness.stopForegroundCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `checkStartPreconditions validates enabled networks and physical connectivity`() {
        val onlineHarness = TestHarness(initialOnline = true)
        val offlineHarness = TestHarness(initialOnline = false)
        try {
            onlineHarness.drainIo()
            offlineHarness.drainIo()
            assertEquals("error_no_enabled_networks", onlineHarness.controller.checkStartPreconditions(emptyList()))

            val publicNet =
                sampleNetwork("pub").copy(
                    config = NetworkConfig(networkName = "pub", networkingMethod = NetworkingMethod.PublicServer),
                )
            val standaloneNet =
                sampleNetwork("solo").copy(
                    config = NetworkConfig(networkName = "solo", networkingMethod = NetworkingMethod.Standalone),
                )

            assertEquals(null, onlineHarness.controller.checkStartPreconditions(listOf(publicNet)))
            assertEquals("error_no_network", offlineHarness.controller.checkStartPreconditions(listOf(publicNet)))
            assertEquals(null, offlineHarness.controller.checkStartPreconditions(listOf(standaloneNet)))
        } finally {
            onlineHarness.close()
            offlineHarness.close()
        }
    }

    private class FakeNativeEngineBridge(
        private val onRunInstance: ((String) -> Int)? = null,
        private val onCollectInfos: (() -> String?)? = null,
        private val lastErrorMessage: String? = null,
    ) : NativeEngineBridge {
        val runCalls = AtomicInteger(0)
        val retainCalls = AtomicInteger(0)
        val stopAllCalls = AtomicInteger(0)

        override fun runNetworkInstance(config: String): Int {
            runCalls.incrementAndGet()
            return onRunInstance?.invoke(config) ?: 0
        }

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
            retainCalls.incrementAndGet()
            if (instanceNames == null) {
                stopAllCalls.incrementAndGet()
            }
            return 0
        }

        override fun collectNetworkInfos(maxLength: Int): String? = onCollectInfos?.invoke()

        override fun getLastError(): String? = lastErrorMessage
    }

    private class EngineHarness(
        onRunInstance: ((String) -> Int)? = null,
        onCollectInfos: (() -> String?)? = null,
        lastErrorMessage: String? = null,
        initialOnline: Boolean = true,
        initialSettings: AppSettings = AppSettings(),
        initialNetworks: List<SavedNetwork> = emptyList(),
        private val prepareVpnResult: () -> Intent? = { null },
        private val onStartVpnTun: (TunSpec) -> Unit = {},
    ) {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "vpn-lifecycle-engine-io")
            }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val nativeBridge = FakeNativeEngineBridge(onRunInstance, onCollectInfos, lastErrorMessage)
        val engine =
            EasyTierEngine(
                appContext = null,
                nativeBridge = nativeBridge,
                ioDispatcher = ioDispatcher,
            )

        val online = MutableStateFlow(initialOnline)
        val settingsFlow = MutableStateFlow(initialSettings)
        val networksFlow = MutableStateFlow(initialNetworks)
        val desiredRunningHistory: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())
        val stopTunCount = AtomicInteger(0)
        val stopForegroundCount = AtomicInteger(0)
        val startForegroundCount = AtomicInteger(0)
        val toastMessages: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val permissionAlerts: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
        val failureAlerts: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

        val connectivityMonitor =
            object : ConnectivityMonitorPort {
                override val hasPhysicalNetwork = online

                override fun querySnapshot() =
                    NetworkConnectivityMonitor.ConnectivitySnapshot(
                        hasPhysicalNetwork = online.value,
                        hasValidatedInternet = online.value,
                    )

                override fun start() = Unit

                override fun stop() = Unit

                override fun triggerDiscoveryBurst() = Unit

                override fun cancelDiscoveryBurst() = Unit
            }

        val sleepMonitor =
            object : ScreenSleepMonitorPort {
                @Volatile
                override var isStarted: Boolean = false
                override val screenInteractive: Boolean = true

                override fun currentSnapshot() =
                    ScreenSleepSnapshot(
                        screenInteractive = true,
                        isCharging = false,
                        isWirelessDebugging = false,
                    )

                override fun refresh() = currentSnapshot()

                override fun start() {
                    isStarted = true
                }

                override fun stop() {
                    isStarted = false
                }
            }

        val platform =
            object : VpnPlatformBridge {
                override fun prepareVpn() = prepareVpnResult()

                override fun startVpnTun(spec: TunSpec) {
                    onStartVpnTun(spec)
                }

                override fun stopVpnTun() {
                    stopTunCount.incrementAndGet()
                }

                override fun startForegroundService(text: String) {
                    startForegroundCount.incrementAndGet()
                }

                override fun stopForegroundService() {
                    stopForegroundCount.incrementAndGet()
                }

                override fun showToast(message: String) {
                    toastMessages.add(message)
                }

                override fun postVpnPermissionAlert(
                    title: String,
                    message: String,
                ) {
                    permissionAlerts.add(title to message)
                }

                override fun postVpnFailureAlert(
                    title: String,
                    message: String,
                ) {
                    failureAlerts.add(title to message)
                }

                override fun getString(
                    resId: Int,
                    vararg formatArgs: Any,
                ): String = "res_$resId"

                override fun currentElapsedRealtimeMs(): Long = 1_000L

                override fun currentTimeMillis(): Long = 1_700_000_000_000L

                override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                override fun cancelIdleSleepAlarm() = Unit

                override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                override fun cancelBoundaryAlarm() = Unit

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

        val controller =
            VpnController(
                engine = engine,
                settingsSource =
                    object : com.easytier.android.data.store.SettingsSource {
                        override val settings = settingsFlow

                        override suspend fun setServiceDesiredRunning(running: Boolean) {
                            desiredRunningHistory.add(running)
                            settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                        }
                    },
                networksSource =
                    object : com.easytier.android.data.store.NetworksSource {
                        override val networks = networksFlow
                    },
                platform = platform,
                connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                screenSleepMonitorFactory = { _ -> sleepMonitor },
                dispatcher = ioDispatcher,
            )

        suspend fun awaitState(
            expected: ServiceLifecycleState,
            timeoutMs: Long = 3_000L,
        ) {
            withTimeout(timeoutMs) {
                while (controller.lifecycleState.value != expected) {
                    delay(10L)
                }
            }
        }

        fun close() {
            controller.shutdown()
            runCatching { ioExecutor.submit {}.get(2, TimeUnit.SECONDS) }
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `startService enters Starting before engine reports Running and promotes once instance runs`() =
        runBlocking {
            val runEntered = CountDownLatch(1)
            val allowRunFinish = CountDownLatch(1)
            val harness =
                EngineHarness(
                    onRunInstance = {
                        runEntered.countDown()
                        allowRunFinish.await(5, TimeUnit.SECONDS)
                        0
                    },
                )
            try {
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertFalse(harness.controller.serviceRunning.value)

                val net = sampleNetwork("mesh-promote")
                assertTrue(harness.controller.startService(listOf(net)).isSuccess)

                // Synchronously enters Starting before engine completes startup.
                assertEquals(ServiceLifecycleState.Starting, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)

                // Even while native engine runNetworkInstance is executing, state remains Starting.
                assertTrue(runEntered.await(5, TimeUnit.SECONDS))
                assertEquals(ServiceLifecycleState.Starting, harness.controller.lifecycleState.value)
                assertTrue(harness.engine.states.value["mesh-promote"] is InstanceState.Starting)

                // Once engine instance enters Running, lifecycleState promotes to Running.
                allowRunFinish.countDown()
                harness.awaitState(ServiceLifecycleState.Running)
                assertEquals(ServiceLifecycleState.Running, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
                assertTrue(harness.engine.states.value["mesh-promote"] is InstanceState.Running)
            } finally {
                allowRunFinish.countDown()
                harness.close()
            }
        }

    @Test
    fun `stopService while Starting cancels in-flight startup and returns cleanly to Stopped`() =
        runBlocking {
            val runEntered = CountDownLatch(1)
            val allowRunFinish = CountDownLatch(1)
            val harness =
                EngineHarness(
                    onRunInstance = {
                        runEntered.countDown()
                        allowRunFinish.await(5, TimeUnit.SECONDS)
                        0
                    },
                )
            try {
                val net = sampleNetwork("mesh-cancel")
                assertTrue(harness.controller.startService(listOf(net)).isSuccess)
                assertEquals(ServiceLifecycleState.Starting, harness.controller.lifecycleState.value)

                assertTrue(runEntered.await(5, TimeUnit.SECONDS))
                assertEquals(ServiceLifecycleState.Starting, harness.controller.lifecycleState.value)

                // User toggles service switch off while still Starting.
                harness.controller.stopService()
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertFalse(harness.controller.serviceRunning.value)

                // Unblock in-flight native start; controller must stay Stopped and tear down resources.
                allowRunFinish.countDown()
                withTimeout(3_000L) {
                    while (harness.stopTunCount.get() < 1 || harness.stopForegroundCount.get() < 1) {
                        delay(10L)
                    }
                }
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertFalse(harness.controller.serviceRunning.value)
                assertFalse(harness.settingsFlow.value.serviceDesiredRunning)
                assertFalse(harness.sleepMonitor.isStarted)
                assertEquals(0, harness.startForegroundCount.get())
                assertTrue(harness.controller.runningConfigsSnapshot().isEmpty())
            } finally {
                allowRunFinish.countDown()
                harness.close()
            }
        }

    @Test
    fun `unchecking or deleting last active network tears down TUN, foreground service, and transitions to Stopped`() =
        runBlocking {
            val net1 = sampleNetwork("mesh-last-1")
            val net2 = sampleNetwork("mesh-last-2")
            val harness = EngineHarness()
            try {
                // Start with 2 networks; stopping 1 keeps service Running.
                assertTrue(harness.controller.startService(listOf(net1, net2)).isSuccess)
                harness.awaitState(ServiceLifecycleState.Running)

                harness.controller.onEnabledChanged(net1, false)
                withTimeout(3_000L) {
                    while (harness.controller.runningConfigsSnapshot().containsKey("mesh-last-1")) {
                        delay(10L)
                    }
                }
                assertEquals(ServiceLifecycleState.Running, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
                assertEquals(0, harness.stopTunCount.get())

                // Unchecking the final active network tears down the service completely.
                harness.controller.onEnabledChanged(net2, false)
                harness.awaitState(ServiceLifecycleState.Stopped)
                assertFalse(harness.controller.serviceRunning.value)
                assertFalse(harness.settingsFlow.value.serviceDesiredRunning)
                assertEquals(1, harness.stopTunCount.get())
                assertEquals(1, harness.stopForegroundCount.get())
                assertFalse(harness.sleepMonitor.isStarted)

                // Start again with 1 network and delete it via stopNetwork: also tears down to Stopped.
                assertTrue(harness.controller.startService(listOf(net1)).isSuccess)
                harness.awaitState(ServiceLifecycleState.Running)

                harness.controller.stopNetwork(net1)
                harness.awaitState(ServiceLifecycleState.Stopped)
                assertFalse(harness.controller.serviceRunning.value)
                assertFalse(harness.settingsFlow.value.serviceDesiredRunning)
                assertEquals(2, harness.stopTunCount.get())
                assertEquals(2, harness.stopForegroundCount.get())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `persistent recovery stays Offline when waiting for connectivity and promotes to Running when online`() =
        runBlocking {
            val net = sampleNetwork("mesh-always-on")
            val harness =
                EngineHarness(
                    initialOnline = false,
                    initialSettings = AppSettings(autoStartOnBoot = true),
                    initialNetworks = listOf(net),
                )
            try {
                val recovered = harness.controller.recoverFromSystemRestart(isAlwaysOnVpn = true)
                assertTrue(recovered)
                assertEquals(ServiceLifecycleState.Offline, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
                assertEquals(0, harness.stopTunCount.get())

                // Physical connectivity returns -> transitions to Running.
                harness.online.value = true
                harness.awaitState(ServiceLifecycleState.Running)
                assertEquals(ServiceLifecycleState.Running, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced restores service when desired running`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-replaced")
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, autoStartOnBoot = false),
                    initialNetworks = listOf(net),
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.Recovered, outcome)
                harness.awaitState(ServiceLifecycleState.Running)
                assertEquals(ServiceLifecycleState.Running, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
                assertEquals(1, harness.startForegroundCount.get())
                assertTrue(harness.permissionAlerts.isEmpty())
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced does not start manually stopped service even when autoStartOnBoot is true`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-stopped")
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = false, autoStartOnBoot = true),
                    initialNetworks = listOf(net),
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.SkippedNotDesired, outcome)
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertFalse(harness.controller.serviceRunning.value)
                assertEquals(0, harness.startForegroundCount.get())
                assertTrue(harness.permissionAlerts.isEmpty())
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced is idempotent when service is already running`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-already-running")
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true),
                    initialNetworks = listOf(net),
                )
            try {
                assertTrue(harness.controller.startService(listOf(net)).isSuccess)
                harness.awaitState(ServiceLifecycleState.Running)
                val startCountBefore = harness.startForegroundCount.get()

                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.AlreadyRunning, outcome)
                assertEquals(ServiceLifecycleState.Running, harness.controller.lifecycleState.value)
                assertTrue(harness.controller.serviceRunning.value)
                assertEquals(startCountBefore, harness.startForegroundCount.get())
                assertTrue(harness.permissionAlerts.isEmpty())
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced skips when no networks are enabled`() =
        runBlocking {
            val disabledNet = sampleNetwork("mesh-pkg-disabled").copy(enabled = false)
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, enableVpn = true),
                    initialNetworks = listOf(disabledNet),
                    prepareVpnResult = { Intent() },
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.SkippedNoEnabledNetworks, outcome)
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertEquals(0, harness.startForegroundCount.get())
                assertTrue(harness.permissionAlerts.isEmpty())
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced posts permission alert when vpn permission is missing`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-no-perm")
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, enableVpn = true),
                    initialNetworks = listOf(net),
                    prepareVpnResult = { Intent() },
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.PermissionRequired, outcome)
                assertEquals(ServiceLifecycleState.Stopped, harness.controller.lifecycleState.value)
                assertEquals(0, harness.startForegroundCount.get())
                assertEquals(1, harness.permissionAlerts.size)
                assertEquals("res_${R.string.vpn_post_update_permission_title}", harness.permissionAlerts.single().first)
                assertEquals("res_${R.string.vpn_post_update_permission_text}", harness.permissionAlerts.single().second)
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced ignores vpn permission when enableVpn is false`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-engine-only")
            val harness =
                EngineHarness(
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, enableVpn = false),
                    initialNetworks = listOf(net),
                    prepareVpnResult = { Intent() },
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.Recovered, outcome)
                assertTrue(harness.controller.serviceRunning.value)
                assertTrue(harness.permissionAlerts.isEmpty())
                assertTrue(harness.failureAlerts.isEmpty())
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced posts failure alert when engine startup fails`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-start-fail")
            val harness =
                EngineHarness(
                    onRunInstance = { -1 },
                    lastErrorMessage = "mock jni error",
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, enableVpn = true),
                    initialNetworks = listOf(net),
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.Failed, outcome)
                assertTrue(harness.permissionAlerts.isEmpty())
                assertEquals(1, harness.failureAlerts.size)
                assertEquals("res_${R.string.vpn_alert_title}", harness.failureAlerts.single().first)
                assertEquals("res_${R.string.error_instance_start_failed}", harness.failureAlerts.single().second)
            } finally {
                harness.close()
            }
        }

    @Test
    fun `recoverFromPackageReplaced posts failure alert when tun startup fails`() =
        runBlocking {
            val net = sampleNetwork("mesh-pkg-tun-fail")
            val infosJson =
                """
                {
                  "map": {
                    "${net.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": {
                          "address": { "addr": 177246210 },
                          "network_length": 24
                        }
                      },
                      "routes": [],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()
            val harness =
                EngineHarness(
                    onCollectInfos = { infosJson },
                    initialOnline = true,
                    initialSettings = AppSettings(serviceDesiredRunning = true, enableVpn = true),
                    initialNetworks = listOf(net),
                    onStartVpnTun = { throw IllegalStateException("tun start failed") },
                )
            try {
                val outcome = harness.controller.recoverFromPackageReplaced()
                assertEquals(PackageReplaceRecoveryOutcome.Recovered, outcome)
                harness.engine.refreshStatusNow()
                withTimeout(3_000L) {
                    while (harness.failureAlerts.isEmpty()) {
                        delay(10L)
                    }
                }
                assertTrue(harness.permissionAlerts.isEmpty())
                assertEquals(1, harness.failureAlerts.size)
                assertEquals("res_${R.string.vpn_alert_title}", harness.failureAlerts.single().first)
                assertEquals("res_${R.string.error_vpn_start_failed}", harness.failureAlerts.single().second)
            } finally {
                harness.close()
            }
        }

    @Test
    fun `startNetwork uses atomic restartEngineInstance when alreadyRunning and configChanged and keeps lifecycle active`() =
        runBlocking {
            val net = sampleNetwork("mesh-atomic")
            val restartCalls = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val stopCalls = AtomicInteger(0)
            val startCalls = AtomicInteger(0)
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "vpn-atomic-reload-io")
                }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = ioDispatcher)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networksFlow = MutableStateFlow(listOf(net))
            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    override val isStarted: Boolean = false
                    override val screenInteractive: Boolean = true

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() = Unit

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() = Unit

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = ioDispatcher,
                    startEngineInstance = { n, toml, resetIdleClock, enableFastBootstrap ->
                        startCalls.incrementAndGet()
                        engine.start(n, toml, resetIdleClock, enableFastBootstrap)
                    },
                    stopEngineInstance = { name ->
                        stopCalls.incrementAndGet()
                        engine.stop(name)
                    },
                    restartEngineInstance = { n, toml ->
                        restartCalls.add(n.config.networkName to toml)
                        engine.restart(n, toml)
                    },
                )
            try {
                assertTrue(controller.startService(listOf(net)).isSuccess)
                withTimeout(3_000L) {
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running) {
                        delay(10L)
                    }
                }
                assertTrue(controller.serviceRunning.value)

                val observedLifecycle = Collections.synchronizedList(mutableListOf<ServiceLifecycleState>())
                val observedServiceRunning = Collections.synchronizedList(mutableListOf<Boolean>())
                val observedInstanceStates = Collections.synchronizedList(mutableListOf<InstanceState?>())
                val lifecycleJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        controller.lifecycleState.collect { observedLifecycle.add(it) }
                    }
                val runningJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        controller.serviceRunning.collect { observedServiceRunning.add(it) }
                    }
                val stateJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        engine.states.collect { observedInstanceStates.add(it["mesh-atomic"]) }
                    }

                val startCountBefore = startCalls.get()
                val updatedNet = net.copy(config = net.config.copy(exitNodes = listOf("10.144.144.5")))
                controller.startNetwork(updatedNet)
                withTimeout(3_000L) {
                    while (controller.runningConfigsSnapshot()["mesh-atomic"]?.exitNodes != listOf("10.144.144.5")) {
                        delay(10L)
                    }
                }

                assertEquals(1, restartCalls.size)
                assertEquals("mesh-atomic", restartCalls.single().first)
                assertTrue(restartCalls.single().second.contains("exit_nodes = [\"10.144.144.5\"]"))
                assertEquals(0, stopCalls.get())
                assertEquals(startCountBefore, startCalls.get())
                assertTrue(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Running, controller.lifecycleState.value)
                assertFalse(observedServiceRunning.any { !it })
                assertFalse(observedLifecycle.any { it == ServiceLifecycleState.Stopped })
                assertFalse(observedInstanceStates.any { it is InstanceState.Stopped })

                lifecycleJob.cancel()
                runningJob.cancel()
                stateJob.cancel()
            } finally {
                controller.shutdown()
                engine.shutdown()
                runCatching { ioExecutor.submit {}.get(2, TimeUnit.SECONDS) }
                ioExecutor.shutdownNow()
            }
        }

    @Test
    fun `stopService releases startMutex before stopAllEngineInstances so rapid restart acquires startMutex immediately`() =
        runBlocking {
            val stopAllEntered = CompletableDeferred<Unit>()
            val allowStopAllFinish = CompletableDeferred<Unit>()
            val blockNextStopAll = AtomicBoolean(false)
            val stopAllCalls = AtomicInteger(0)

            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
                        if (instanceNames == null || instanceNames.isEmpty()) {
                            stopAllCalls.incrementAndGet()
                            if (blockNextStopAll.compareAndSet(true, false)) {
                                stopAllEntered.complete(Unit)
                                runBlocking { allowStopAllFinish.await() }
                            }
                        }
                        return 0
                    }

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networks = listOf(sampleNetwork("fast-1"), sampleNetwork("fast-2"))
            val networksFlow = MutableStateFlow(networks)
            val desiredRunningHistory = Collections.synchronizedList(mutableListOf<Boolean>())
            val connectivityStartCount = AtomicInteger(0)
            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() {
                        connectivityStartCount.incrementAndGet()
                    }

                    override fun stop() = Unit

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    @Volatile
                    override var isStarted: Boolean = false
                        private set

                    override val screenInteractive: Boolean = true

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() = Unit

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() = Unit

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                desiredRunningHistory.add(running)
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )

            try {
                assertTrue(controller.startServiceAndAwait(networks).isSuccess)
                assertEquals(setOf("fast-1", "fast-2"), controller.runningConfigsSnapshot().keys)

                blockNextStopAll.set(true)
                val stopJob = async(Dispatchers.IO) { controller.stopServiceAndAwait() }
                withTimeout(2_000L) { stopAllEntered.await() }

                // While stop's engine.stopAll() is blocked, startMutex MUST already be released.
                assertFalse("startMutex must be released before engine.stopAll()", controller.isStartMutexLocked())
                assertFalse(controller.serviceRunning.value)

                val startsBeforeRestart = connectivityStartCount.get()
                assertTrue(controller.startService(networks).isSuccess)

                // Rapid restart must acquire startMutex immediately and start monitors
                // even before stop's stopAllEngineInstances is unblocked.
                withTimeout(2_000L) {
                    while (connectivityStartCount.get() <= startsBeforeRestart || !sleepMonitor.isStarted) {
                        delay(10L)
                    }
                }
                assertTrue(controller.serviceRunning.value)

                // Now unblock stop's stopAll and wait for stop teardown and restart to settle.
                allowStopAllFinish.complete(Unit)
                withTimeout(3_000L) {
                    stopJob.await()
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running ||
                        controller.runningConfigsSnapshot().keys != setOf("fast-1", "fast-2")
                    ) {
                        delay(10L)
                    }
                }

                assertTrue(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Running, controller.lifecycleState.value)
                assertEquals(setOf("fast-1", "fast-2"), controller.runningConfigsSnapshot().keys)
                assertTrue(engine.states.value["fast-1"] is InstanceState.Running)
                assertTrue(engine.states.value["fast-2"] is InstanceState.Running)
            } finally {
                if (!allowStopAllFinish.isCompleted) allowStopAllFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `delayed stop teardown aborts on newer lifecycleEpoch and does not stop newly started resources`() =
        runBlocking {
            val sleepStopEntered = CompletableDeferred<Unit>()
            val allowSleepStopResume = CompletableDeferred<Unit>()
            val pauseNextSleepStop = AtomicBoolean(false)

            val connectivityStopCount = AtomicInteger(0)
            val desiredRunningFalseCount = AtomicInteger(0)
            val stopTunCount = AtomicInteger(0)
            val stopForegroundCount = AtomicInteger(0)
            val stopAllCalls = AtomicInteger(0)

            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
                        if (instanceNames == null || instanceNames.isEmpty()) {
                            stopAllCalls.incrementAndGet()
                        }
                        return 0
                    }

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val net = sampleNetwork("epoch-guarded")
            val networksFlow = MutableStateFlow(listOf(net))
            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() = Unit

                    override fun stop() {
                        connectivityStopCount.incrementAndGet()
                    }

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    @Volatile
                    override var isStarted: Boolean = false
                        private set

                    override val screenInteractive: Boolean = true

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                        if (pauseNextSleepStop.compareAndSet(true, false)) {
                            sleepStopEntered.complete(Unit)
                            runBlocking { allowSleepStopResume.await() }
                        }
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() {
                        stopTunCount.incrementAndGet()
                    }

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() {
                        stopForegroundCount.incrementAndGet()
                    }

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                if (!running) desiredRunningFalseCount.incrementAndGet()
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                )

            try {
                assertTrue(controller.startServiceAndAwait(listOf(net)).isSuccess)
                assertEquals(setOf("epoch-guarded"), controller.runningConfigsSnapshot().keys)

                // Pause unlocked stop teardown inside screenSleepMonitor.stop().
                pauseNextSleepStop.set(true)
                val stopJob = async(Dispatchers.IO) { controller.stopServiceAndAwait() }
                withTimeout(2_000L) { sleepStopEntered.await() }
                assertFalse("startMutex must be released during unlocked teardown", controller.isStartMutexLocked())

                // Run a fresh startService to completion while the old stop teardown is paused.
                assertTrue(controller.startServiceAndAwait(listOf(net)).isSuccess)
                assertTrue(controller.serviceRunning.value)
                assertTrue(sleepMonitor.isStarted)
                assertTrue(settingsFlow.value.serviceDesiredRunning)

                val connectivityStopsBeforeResume = connectivityStopCount.get()
                val desiredRunningFalseBeforeResume = desiredRunningFalseCount.get()
                val stopTunBeforeResume = stopTunCount.get()
                val stopForegroundBeforeResume = stopForegroundCount.get()
                val stopAllBeforeResume = stopAllCalls.get()

                // Resume the stale stop teardown; epoch guards must abort all remaining steps.
                allowSleepStopResume.complete(Unit)
                withTimeout(2_000L) { stopJob.await() }

                assertEquals(connectivityStopsBeforeResume, connectivityStopCount.get())
                assertEquals(desiredRunningFalseBeforeResume, desiredRunningFalseCount.get())
                assertEquals(stopTunBeforeResume, stopTunCount.get())
                assertEquals(stopForegroundBeforeResume, stopForegroundCount.get())
                assertEquals(stopAllBeforeResume, stopAllCalls.get())
                assertTrue(sleepMonitor.isStarted)
                assertTrue(settingsFlow.value.serviceDesiredRunning)
                assertTrue(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Running, controller.lifecycleState.value)
                assertEquals(setOf("epoch-guarded"), controller.runningConfigsSnapshot().keys)
                assertTrue(engine.states.value["epoch-guarded"] is InstanceState.Running)
            } finally {
                if (!allowSleepStopResume.isCompleted) allowSleepStopResume.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `startEngineBatch and startEngineInstance release startMutex and clean up orphaned instances after stopService`() =
        runBlocking {
            val batchEntered = CompletableDeferred<Unit>()
            val allowBatchFinish = CompletableDeferred<Unit>()
            val blockNextBatch = AtomicBoolean(false)

            val singleEntered = CompletableDeferred<Unit>()
            val allowSingleFinish = CompletableDeferred<Unit>()
            val blockNextSingle = AtomicBoolean(false)

            val stoppedManyIds = java.util.concurrent.CopyOnWriteArrayList<String>()
            val stoppedSingleIds = java.util.concurrent.CopyOnWriteArrayList<String>()

            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("batch-orphan")
            val netB = sampleNetwork("single-orphan")
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    @Volatile
                    override var isStarted: Boolean = false
                        private set

                    override val screenInteractive: Boolean = true

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() = Unit

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() = Unit

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries ->
                        if (blockNextBatch.compareAndSet(true, false)) {
                            batchEntered.complete(Unit)
                            allowBatchFinish.await()
                        }
                        entries.associate { (net, _) -> net.id to Result.success(Unit) }
                    },
                    startEngineInstance = { _, _, _, _ ->
                        if (blockNextSingle.compareAndSet(true, false)) {
                            singleEntered.complete(Unit)
                            allowSingleFinish.await()
                        }
                        Result.success(Unit)
                    },
                    stopManyEngineInstances = { ids ->
                        stoppedManyIds.addAll(ids)
                    },
                    stopEngineInstance = { id ->
                        stoppedSingleIds.add(id)
                    },
                )

            try {
                // Part 1: Block startEngineBatch, assert startMutex is unlocked, stopService completes immediately,
                // and orphaned batch instance is cleaned up once unblocked.
                blockNextBatch.set(true)
                assertTrue(controller.startService(listOf(netA)).isSuccess)
                withTimeout(2_000L) { batchEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before startEngineBatch()")

                withTimeout(2_000L) { controller.stopServiceAndAwait() }
                assertFalse(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)

                allowBatchFinish.complete(Unit)
                withTimeout(2_000L) {
                    while (!stoppedManyIds.contains(netA.id)) {
                        delay(10L)
                    }
                }
                assertTrue(controller.runningConfigsSnapshot().isEmpty())
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)

                // Part 2: Start service normally, then block startEngineInstance on a second network,
                // assert startMutex is unlocked, stopService completes immediately, and orphan is stopped.
                assertTrue(controller.startServiceAndAwait(listOf(netA)).isSuccess)
                assertEquals(setOf(netA.id), controller.runningConfigsSnapshot().keys)

                blockNextSingle.set(true)
                controller.startNetwork(netB)
                withTimeout(2_000L) { singleEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before startEngineInstance()")

                withTimeout(2_000L) { controller.stopServiceAndAwait() }
                assertFalse(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)

                allowSingleFinish.complete(Unit)
                withTimeout(2_000L) {
                    while (!stoppedSingleIds.contains(netB.id)) {
                        delay(10L)
                    }
                }
                assertTrue(controller.runningConfigsSnapshot().isEmpty())
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)
            } finally {
                if (!allowBatchFinish.isCompleted) allowBatchFinish.complete(Unit)
                if (!allowSingleFinish.isCompleted) allowSingleFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `stale slow startNetwork does not overwrite newer stopNetwork and cleans up orphan`() =
        runBlocking {
            val singleEntered = CompletableDeferred<Unit>()
            val allowSingleFinish = CompletableDeferred<Unit>()
            val stoppedSingleIds = java.util.concurrent.CopyOnWriteArrayList<String>()

            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("keep-running")
            val netB = sampleNetwork("racy-toggle")
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    override val isStarted: Boolean = true
                    override val screenInteractive: Boolean = true

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() = Unit

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() = Unit

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries ->
                        entries.associate { (net, _) -> net.id to Result.success(Unit) }
                    },
                    startEngineInstance = { net, _, _, _ ->
                        if (net.id == netB.id) {
                            singleEntered.complete(Unit)
                            allowSingleFinish.await()
                        }
                        Result.success(Unit)
                    },
                    stopEngineInstance = { id ->
                        stoppedSingleIds.add(id)
                    },
                )

            try {
                assertTrue(controller.startServiceAndAwait(listOf(netA)).isSuccess)
                controller.startNetwork(netB)
                withTimeout(2_000L) { singleEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before startEngineInstance()")

                // Stop netB while its slow startNetwork is still in flight.
                controller.stopNetwork(netB)
                withTimeout(2_000L) {
                    while (!stoppedSingleIds.contains(netB.id)) {
                        delay(10L)
                    }
                }
                val stopsAfterStopNetwork = stoppedSingleIds.count { it == netB.id }

                // Unblock the stale slow startNetwork; generation guard must prevent map mutation and stop orphan.
                allowSingleFinish.complete(Unit)
                withTimeout(2_000L) {
                    while (stoppedSingleIds.count { it == netB.id } <= stopsAfterStopNetwork) {
                        delay(10L)
                    }
                }
                assertEquals(setOf(netA.id), controller.runningConfigsSnapshot().keys)
            } finally {
                if (!allowSingleFinish.isCompleted) allowSingleFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `startNetworkAndAwait returns success or failure and survives caller cancellation`() =
        runBlocking {
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("alpha")
            val netFail = sampleNetwork("failing")
            val networksFlow = MutableStateFlow(listOf(netA, netFail))
            val enteredStart = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val completedOnController = CompletableDeferred<Unit>()
            val startCount = AtomicInteger(0)

            val connectivityMonitor =
                object : ConnectivityMonitorPort {
                    override val hasPhysicalNetwork = MutableStateFlow(true)

                    override fun querySnapshot() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun triggerDiscoveryBurst() = Unit

                    override fun cancelDiscoveryBurst() = Unit
                }
            val sleepMonitor =
                object : ScreenSleepMonitorPort {
                    override val isStarted: Boolean = true
                    override val screenInteractive: Boolean = true

                    override fun start() = Unit

                    override fun stop() = Unit

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val platform =
                object : VpnPlatformBridge {
                    override fun prepareVpn() = null

                    override fun startVpnTun(spec: TunSpec) = Unit

                    override fun stopVpnTun() = Unit

                    override fun startForegroundService(text: String) = Unit

                    override fun stopForegroundService() = Unit

                    override fun showToast(message: String) = Unit

                    override fun getString(
                        resId: Int,
                        vararg formatArgs: Any,
                    ): String = "res_$resId"

                    override fun currentElapsedRealtimeMs(): Long = 1_000L

                    override fun currentTimeMillis(): Long = 1_000L

                    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

                    override fun cancelIdleSleepAlarm() = Unit

                    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

                    override fun cancelBoundaryAlarm() = Unit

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

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        object : com.easytier.android.data.store.SettingsSource {
                            override val settings = settingsFlow

                            override suspend fun setServiceDesiredRunning(running: Boolean) {
                                settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                            }
                        },
                    networksSource =
                        object : com.easytier.android.data.store.NetworksSource {
                            override val networks = networksFlow
                        },
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries ->
                        entries.associate { (net, _) -> net.id to Result.success(Unit) }
                    },
                    startEngineInstance = { net, _, _, _ ->
                        startCount.incrementAndGet()
                        if (net.id == netFail.id) {
                            return@VpnController Result.failure(IllegalStateException("start failed"))
                        }
                        if (net.id == netA.id && net.config.exitNodes == listOf("10.144.0.5")) {
                            enteredStart.complete(Unit)
                            allowFinish.await()
                            completedOnController.complete(Unit)
                        }
                        Result.success(Unit)
                    },
                )

            try {
                // 1. Success path returns Result.success
                assertTrue(controller.startNetworkAndAwait(netA).isSuccess)
                assertTrue(controller.runningConfigsSnapshot().containsKey(netA.id))

                // 2. Failure path returns Result.failure with cause
                val failure = controller.startNetworkAndAwait(netFail)
                assertTrue(failure.isFailure)
                assertEquals("start failed", failure.exceptionOrNull()?.message)

                // 3. Cancelling the caller while startNetworkAndAwait is in-flight does not abort the reload
                val updatedNetA =
                    netA.copy(config = netA.config.copy(exitNodes = listOf("10.144.0.5")))
                val callerJob =
                    launch(Dispatchers.IO) {
                        controller.startNetworkAndAwait(updatedNetA)
                    }
                withTimeout(2_000L) { enteredStart.await() }
                callerJob.cancel()
                callerJob.join()

                allowFinish.complete(Unit)
                withTimeout(2_000L) { completedOnController.await() }
                withTimeout(2_000L) {
                    while (controller.runningConfigsSnapshot()[netA.id]?.exitNodes != listOf("10.144.0.5")) {
                        delay(10L)
                    }
                }
                assertEquals(listOf("10.144.0.5"), controller.runningConfigsSnapshot()[netA.id]?.exitNodes)
            } finally {
                if (!allowFinish.isCompleted) allowFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `startService fatal background error posts failure alert when no UI collector is active`() =
        runBlocking {
            val net = sampleNetwork("mesh-bg-fail")
            val harness =
                EngineHarness(
                    onRunInstance = { -1 },
                    lastErrorMessage = "fatal-engine-error",
                    initialNetworks = listOf(net),
                )
            try {
                assertTrue(harness.controller.startService(listOf(net)).isSuccess)
                withTimeout(3_000L) {
                    while (harness.failureAlerts.isEmpty()) {
                        delay(10L)
                    }
                }
                assertEquals(1, harness.failureAlerts.size)
                assertEquals("res_${R.string.vpn_alert_title}", harness.failureAlerts.single().first)
                assertEquals("res_${R.string.error_instance_start_failed}", harness.failureAlerts.single().second)
            } finally {
                harness.close()
            }
        }

    @Test
    fun `startServiceAndAwait fatal background error posts failure alert when no UI collector is active`() =
        runBlocking {
            val net = sampleNetwork("mesh-await-fail")
            val harness =
                EngineHarness(
                    onRunInstance = { -1 },
                    lastErrorMessage = "fatal-await-error",
                    initialNetworks = listOf(net),
                )
            try {
                val result = harness.controller.startServiceAndAwait(listOf(net))
                assertTrue(result.isFailure)
                assertEquals(1, harness.failureAlerts.size)
                assertEquals("res_${R.string.vpn_alert_title}", harness.failureAlerts.single().first)
                assertEquals("res_${R.string.error_instance_start_failed}", harness.failureAlerts.single().second)
            } finally {
                harness.close()
            }
        }

    @Test
    fun `foreground serviceErrors collector receives error without posting background failure alert`() =
        runBlocking {
            val net = sampleNetwork("mesh-fg-fail")
            val harness =
                EngineHarness(
                    onRunInstance = { -1 },
                    lastErrorMessage = "fg-engine-error",
                    initialNetworks = listOf(net),
                )
            val collected = Collections.synchronizedList(mutableListOf<String>())
            val subscribed = CompletableDeferred<Unit>()
            val collectorJob =
                launch(Dispatchers.Default) {
                    harness.controller.serviceErrors
                        .onSubscription { subscribed.complete(Unit) }
                        .collect { collected.add(it) }
                }
            try {
                withTimeout(2_000L) { subscribed.await() }
                val result = harness.controller.startServiceAndAwait(listOf(net))
                assertTrue(result.isFailure)
                withTimeout(2_000L) {
                    while (collected.isEmpty()) {
                        delay(10L)
                    }
                }
                assertEquals(listOf("res_${R.string.error_instance_start_failed}"), collected)
                assertTrue(harness.failureAlerts.isEmpty())
                assertTrue(harness.toastMessages.isEmpty())
            } finally {
                collectorJob.cancel()
                harness.close()
            }
        }

    @Test
    fun `transient error_network_lost while service remains active does not post failure alert`() =
        runBlocking {
            val net = sampleNetwork("mesh-offline-transient")
            val harness =
                EngineHarness(
                    onRunInstance = { 0 },
                    initialNetworks = listOf(net),
                )
            try {
                assertTrue(harness.controller.startService(listOf(net)).isSuccess)
                withTimeout(3_000L) {
                    while (!harness.controller.runningConfigsSnapshot().containsKey(net.id)) {
                        delay(10L)
                    }
                }
                harness.online.value = false
                withTimeout(4_000L) {
                    while (!harness.toastMessages.contains("res_${R.string.error_network_lost}")) {
                        delay(20L)
                    }
                }
                assertTrue(harness.controller.serviceRunning.value)
                assertTrue(
                    "Expected no failure alert for transient offline warning, got: ${harness.failureAlerts}",
                    harness.failureAlerts.isEmpty(),
                )
            } finally {
                harness.close()
            }
        }

    @Test
    fun `boot recovery suppresses background failure alerts on error`() =
        runBlocking {
            val net = sampleNetwork("mesh-boot-fail")
            val harness =
                EngineHarness(
                    onRunInstance = { -1 },
                    lastErrorMessage = "boot-engine-error",
                    initialNetworks = listOf(net),
                )
            try {
                harness.controller.startServiceWithNetworksAndAwait(listOf(net))
                delay(100L)
                assertTrue(harness.failureAlerts.isEmpty())
                assertTrue(harness.toastMessages.isEmpty())
            } finally {
                harness.close()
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
