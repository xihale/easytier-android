package com.easytier.android.core.vpn

import android.content.ContextWrapper
import android.content.Intent
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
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
import java.util.concurrent.atomic.AtomicLong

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
            FakeScreenSleepMonitor(
                onStart = {
                    events.add(IpcEvent("sleep.start", Thread.currentThread().name))
                    sleepStartCount.incrementAndGet()
                },
                onStop = {
                    events.add(IpcEvent("sleep.stop", Thread.currentThread().name))
                    sleepStopCount.incrementAndGet()
                },
            )

        val connectivityBridge =
            FakeConnectivitySystemBridge(
                hasPhysicalNetworkProvider = { online.get() },
                isScreenInteractiveProvider = {
                    events.add(IpcEvent("power.isInteractive", Thread.currentThread().name))
                    true
                },
                multicastLock =
                    FakeMulticastLockHandle(
                        onAcquire = {
                            events.add(IpcEvent("multicast.acquire", Thread.currentThread().name))
                            multicastHeld.set(true)
                        },
                        onRelease = {
                            events.add(IpcEvent("multicast.release", Thread.currentThread().name))
                            multicastHeld.set(false)
                        },
                        isHeldProvider = { multicastHeld.get() },
                    ),
                onQuerySystemConnectivity = {
                    events.add(IpcEvent("connectivity.query", Thread.currentThread().name))
                },
                onRegisterNetworkCallback = {
                    events.add(IpcEvent("connectivity.register", Thread.currentThread().name))
                },
                onUnregisterNetworkCallback = {
                    events.add(IpcEvent("connectivity.unregister", Thread.currentThread().name))
                },
            )

        val serviceActions =
            FakeVpnServiceActions(
                onStartVpn = { _, _, _, _, _, _ ->
                    events.add(IpcEvent("service.startVpn", Thread.currentThread().name))
                },
                onStopTun = {
                    events.add(IpcEvent("service.stopTun", Thread.currentThread().name))
                    stopTunCount.incrementAndGet()
                },
                onStartForeground = { _, _, _ ->
                    events.add(IpcEvent("service.startForeground", Thread.currentThread().name))
                },
                onStopForeground = {
                    events.add(IpcEvent("service.stopForeground", Thread.currentThread().name))
                    stopForegroundCount.incrementAndGet()
                },
            )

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

    private class EngineHarness(
        onRunInstance: ((String) -> Int)? = null,
        onCollectInfos: (() -> String?)? = null,
        lastErrorMessage: String? = null,
        initialOnline: Boolean = true,
        initialSettings: AppSettings = AppSettings(),
        initialNetworks: List<SavedNetwork> = emptyList(),
        private val prepareVpnResult: () -> Intent? = { null },
        private val onStartVpnTun: (TunSpec, List<String>, String?, Long?, String?) -> Unit = { _, _, _, _, _ -> },
    ) {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "vpn-lifecycle-engine-io")
            }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val nativeBridge =
            FakeNativeEngineBridge(
                onRunNetworkInstance = onRunInstance,
                onCollectNetworkInfos = { onCollectInfos?.invoke() },
                onGetLastError = { lastErrorMessage },
            )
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

        val connectivityMonitor = FakeConnectivityMonitor(onlineState = online)

        val sleepMonitor = FakeScreenSleepMonitor()

        val platform =
            FakePlatformBridge(
                onPrepareVpn = prepareVpnResult,
                onStartVpnTun = onStartVpnTun,
                onStopVpnTun = { stopTunCount.incrementAndGet() },
                onForegroundStart = { startForegroundCount.incrementAndGet() },
                onForegroundStop = { stopForegroundCount.incrementAndGet() },
                onShowToast = { toastMessages.add(it) },
                onPermissionAlert = { title, message -> permissionAlerts.add(title to message) },
                onFailureAlert = { title, message -> failureAlerts.add(title to message) },
                stringFormatter = { resId, _ -> "res_$resId" },
            )

        val controller =
            VpnController(
                engine = engine,
                settingsSource =
                    FakeSettingsSource(
                        state = settingsFlow,
                        onSetServiceDesiredRunning = { desiredRunningHistory.add(it) },
                    ),
                networksSource = FakeNetworksSource(state = networksFlow),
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
                    onStartVpnTun = { _, _, _, _, _ -> throw IllegalStateException("tun start failed") },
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
            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = ioDispatcher)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networksFlow = MutableStateFlow(listOf(net))
            val connectivityMonitor = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor()
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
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
                FakeNativeEngineBridge(
                    onRetainNetworkInstance = { instanceNames ->
                        if (instanceNames == null || instanceNames.isEmpty()) {
                            stopAllCalls.incrementAndGet()
                            if (blockNextStopAll.compareAndSet(true, false)) {
                                stopAllEntered.complete(Unit)
                                runBlocking { allowStopAllFinish.await() }
                            }
                        }
                        0
                    },
                )

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networks = listOf(sampleNetwork("fast-1"), sampleNetwork("fast-2"))
            val networksFlow = MutableStateFlow(networks)
            val desiredRunningHistory = Collections.synchronizedList(mutableListOf<Boolean>())
            val connectivityStartCount = AtomicInteger(0)
            val connectivityMonitor =
                FakeConnectivityMonitor(
                    onStart = { connectivityStartCount.incrementAndGet() },
                )
            val sleepMonitor = FakeScreenSleepMonitor()
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            state = settingsFlow,
                            onSetServiceDesiredRunning = { desiredRunningHistory.add(it) },
                        ),
                    networksSource = FakeNetworksSource(state = networksFlow),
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
                FakeNativeEngineBridge(
                    onRetainNetworkInstance = { instanceNames ->
                        if (instanceNames == null || instanceNames.isEmpty()) {
                            stopAllCalls.incrementAndGet()
                        }
                        0
                    },
                )

            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val net = sampleNetwork("epoch-guarded")
            val networksFlow = MutableStateFlow(listOf(net))
            val connectivityMonitor =
                FakeConnectivityMonitor(
                    onStop = { connectivityStopCount.incrementAndGet() },
                )
            val sleepMonitor =
                FakeScreenSleepMonitor(
                    onStop = {
                        if (pauseNextSleepStop.compareAndSet(true, false)) {
                            sleepStopEntered.complete(Unit)
                            runBlocking { allowSleepStopResume.await() }
                        }
                    },
                )
            val platform =
                FakePlatformBridge(
                    onStopVpnTun = { stopTunCount.incrementAndGet() },
                    onForegroundStop = { stopForegroundCount.incrementAndGet() },
                    stringFormatter = { resId, _ -> "res_$resId" },
                )
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            state = settingsFlow,
                            onSetServiceDesiredRunning = { running ->
                                if (!running) desiredRunningFalseCount.incrementAndGet()
                            },
                        ),
                    networksSource = FakeNetworksSource(state = networksFlow),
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

            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("batch-orphan")
            val netB = sampleNetwork("single-orphan")
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor()
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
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

            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("keep-running")
            val netB = sampleNetwork("racy-toggle")
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialStarted = true)
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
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
            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("alpha")
            val netFail = sampleNetwork("failing")
            val networksFlow = MutableStateFlow(listOf(netA, netFail))
            val enteredStart = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val completedOnController = CompletableDeferred<Unit>()
            val startCount = AtomicInteger(0)

            val connectivityMonitor = FakeConnectivityMonitor()
            val sleepMonitor = FakeScreenSleepMonitor(initialStarted = true)
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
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

    @Test
    fun `offline startNetwork releases startMutex before failEngineInstance so stopService completes immediately`() =
        runBlocking {
            val failEntered = CompletableDeferred<Unit>()
            val allowFailFinish = CompletableDeferred<Unit>()
            val onlineState = MutableStateFlow(true)
            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("online-keep")
            val netB = sampleNetwork("offline-fail")
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor = FakeConnectivityMonitor(onlineState = onlineState)
            val sleepMonitor = FakeScreenSleepMonitor(initialStarted = true)
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries ->
                        entries.associate { (net, _) -> net.id to Result.success(Unit) }
                    },
                    failEngineInstance = { id, _, _ ->
                        if (id == netB.id) {
                            failEntered.complete(Unit)
                            allowFailFinish.await()
                        }
                    },
                )

            try {
                assertTrue(controller.startServiceAndAwait(listOf(netA)).isSuccess)
                onlineState.value = false

                controller.startNetwork(netB)
                withTimeout(2_000L) { failEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before failEngineInstance() on offline start")

                withTimeout(2_000L) { controller.stopServiceAndAwait() }
                assertFalse(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)
            } finally {
                if (!allowFailFinish.isCompleted) allowFailFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `watchdog abort releases startMutex before failEngineInstance so stopNetwork and stopService do not stall`() =
        runBlocking {
            val failEntered = CompletableDeferred<Unit>()
            val allowFailFinish = CompletableDeferred<Unit>()
            val stoppedIds = java.util.concurrent.CopyOnWriteArrayList<String>()
            val engine = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val netA = sampleNetwork("watchdog-a")
            val netB =
                sampleNetwork("watchdog-b").let { net ->
                    net.copy(config = net.config.copy(networkingMethod = NetworkingMethod.Standalone))
                }
            val networksFlow = MutableStateFlow(listOf(netA, netB))
            val connectivityMonitor = FakeConnectivityMonitor(initialOnline = true)
            val sleepMonitor = FakeScreenSleepMonitor(initialStarted = true)
            val platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" })

            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = FakeSettingsSource(state = settingsFlow),
                    networksSource = FakeNetworksSource(state = networksFlow),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    connectWatchdogTimeoutMs = 50L,
                    startEngineBatch = { entries -> engine.startBatch(entries) },
                    stopEngineInstance = { id -> stoppedIds.add(id) },
                    failEngineInstance = { id, _, _ ->
                        if (id == netA.id && failEntered.complete(Unit)) {
                            allowFailFinish.await()
                        }
                    },
                )

            try {
                assertTrue(controller.startServiceAndAwait(listOf(netA, netB)).isSuccess)
                withTimeout(2_000L) { failEntered.await() }
                awaitStartMutexUnlocked(controller, "startMutex must be released before failEngineInstance() on watchdog abort")

                controller.stopNetwork(netB)
                withTimeout(2_000L) {
                    while (!stoppedIds.contains(netB.id)) {
                        delay(10L)
                    }
                }
                withTimeout(2_000L) { controller.stopServiceAndAwait() }
                assertFalse(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Stopped, controller.lifecycleState.value)
            } finally {
                if (!allowFailFinish.isCompleted) allowFailFinish.complete(Unit)
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `stale offline and watchdog failEngineInstance does not overwrite newer running instance`() =
        runBlocking {
            // Part 1: Offline startNetwork failure superseded by newer online startNetwork
            val offlineFailEntered = CompletableDeferred<Unit>()
            val allowOfflineFail = CompletableDeferred<Unit>()
            val offlineFailDone = CompletableDeferred<Unit>()
            val onlineState = MutableStateFlow(true)
            val engine1 = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val netA = sampleNetwork("keep-a")
            val netB = sampleNetwork("racy-offline")
            val controller1 =
                VpnController(
                    engine = engine1,
                    settingsSource = FakeSettingsSource(state = MutableStateFlow(AppSettings(enableVpn = false))),
                    networksSource = FakeNetworksSource(state = MutableStateFlow(listOf(netA, netB))),
                    platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" }),
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor(onlineState = onlineState) },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor(initialStarted = true) },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries -> engine1.startBatch(entries) },
                    startEngineInstance = { net, toml, resetIdleClock, enableFastBootstrap ->
                        engine1.start(net, toml, resetIdleClock, enableFastBootstrap)
                    },
                    failEngineInstance = { id, msg, shouldProceed ->
                        if (id == netB.id && offlineFailEntered.complete(Unit)) {
                            allowOfflineFail.await()
                            engine1.failInstance(id, msg, shouldProceed = shouldProceed)
                            offlineFailDone.complete(Unit)
                        } else {
                            engine1.failInstance(id, msg, shouldProceed = shouldProceed)
                        }
                    },
                )

            try {
                assertTrue(controller1.startServiceAndAwait(listOf(netA)).isSuccess)
                onlineState.value = false

                val offlineJob = async(Dispatchers.IO) { controller1.startNetworkAndAwait(netB) }
                withTimeout(2_000L) { offlineFailEntered.await() }
                awaitStartMutexUnlocked(controller1, "startMutex must be released before offline failEngineInstance()")

                onlineState.value = true
                assertTrue(controller1.startNetworkAndAwait(netB).isSuccess)
                assertTrue(engine1.states.value[netB.id] is InstanceState.Running)

                allowOfflineFail.complete(Unit)
                withTimeout(2_000L) { offlineFailDone.await() }
                assertTrue(withTimeout(2_000L) { offlineJob.await() }.isFailure)
                assertTrue(
                    "Stale offline failInstance must not overwrite newer Running instance",
                    engine1.states.value[netB.id] is InstanceState.Running,
                )
            } finally {
                if (!allowOfflineFail.isCompleted) allowOfflineFail.complete(Unit)
                controller1.shutdown()
                engine1.shutdown()
            }

            // Part 2: Watchdog abort with service teardown superseded by newer startService
            val watchdogFailEntered = CompletableDeferred<Unit>()
            val allowWatchdogFail = CompletableDeferred<Unit>()
            val watchdogFailDone = CompletableDeferred<Unit>()
            val blockFirstWatchdog = AtomicBoolean(true)
            val engine2 = EasyTierEngine(appContext = null, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val netW = sampleNetwork("racy-watchdog")
            val netWRestarted = netW.copy(config = netW.config.copy(networkingMethod = NetworkingMethod.Standalone))
            val controller2 =
                VpnController(
                    engine = engine2,
                    settingsSource = FakeSettingsSource(state = MutableStateFlow(AppSettings(enableVpn = false))),
                    networksSource = FakeNetworksSource(state = MutableStateFlow(listOf(netW))),
                    platform = FakePlatformBridge(stringFormatter = { resId, _ -> "res_$resId" }),
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor(initialOnline = true) },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor(initialStarted = true) },
                    dispatcher = Dispatchers.IO,
                    connectWatchdogTimeoutMs = 50L,
                    startEngineBatch = { entries -> engine2.startBatch(entries) },
                    failEngineInstance = { id, msg, shouldProceed ->
                        if (blockFirstWatchdog.compareAndSet(true, false)) {
                            watchdogFailEntered.complete(Unit)
                            allowWatchdogFail.await()
                            engine2.failInstance(id, msg, shouldProceed = shouldProceed)
                            watchdogFailDone.complete(Unit)
                        } else {
                            engine2.failInstance(id, msg, shouldProceed = shouldProceed)
                        }
                    },
                )

            try {
                assertTrue(controller2.startServiceAndAwait(listOf(netW)).isSuccess)
                withTimeout(2_000L) { watchdogFailEntered.await() }
                awaitStartMutexUnlocked(controller2, "startMutex must be released before watchdog failEngineInstance()")

                assertTrue(controller2.startServiceAndAwait(listOf(netWRestarted)).isSuccess)
                assertTrue(engine2.states.value[netW.id] is InstanceState.Running)

                allowWatchdogFail.complete(Unit)
                withTimeout(2_000L) { watchdogFailDone.await() }
                assertTrue(
                    "Stale watchdog failInstance must not overwrite newer Running instance",
                    engine2.states.value[netW.id] is InstanceState.Running,
                )
                assertTrue(controller2.serviceRunning.value)
            } finally {
                if (!allowWatchdogFail.isCompleted) allowWatchdogFail.complete(Unit)
                controller2.shutdown()
                engine2.shutdown()
            }
        }

    @Test
    fun `reconnectRunningNetworks returns typed outcomes for inactive, no-running, in-flight, reconnected, sleeping, and failed`() =
        runBlocking {
            val net = sampleNetwork("mesh-reconnect")
            val onlineState = MutableStateFlow(false)
            val elapsedMs = AtomicLong(1_000L)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = FakeNativeEngineBridge(),
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedMs.get() },
                )
            val startEntered = CompletableDeferred<Unit>()
            val allowStartProceed = CompletableDeferred<Unit>()
            val blockNextStart = AtomicBoolean(false)
            val failNextStart = AtomicBoolean(false)
            val sleepMonitor = FakeScreenSleepMonitor(initialStarted = true)
            val platform =
                FakePlatformBridge(
                    elapsedMs = elapsedMs,
                    stringFormatter = { resId, _ -> "res_$resId" },
                )
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            state =
                                MutableStateFlow(
                                    AppSettings(enableVpn = false, autoStartOnBoot = true, idleSleepMinutes = 1),
                                ),
                        ),
                    networksSource = FakeNetworksSource(state = MutableStateFlow(listOf(net))),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor(onlineState = onlineState) },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    startEngineBatch = { entries ->
                        if (blockNextStart.compareAndSet(true, false)) {
                            startEntered.complete(Unit)
                            allowStartProceed.await()
                        }
                        if (failNextStart.get()) {
                            entries.associate { (network, _) ->
                                network.id to Result.failure(IllegalStateException("forced restart failure"))
                            }
                        } else {
                            engine.startBatch(entries)
                        }
                    },
                )

            try {
                // 1. Stopped / inactive -> SkippedInactiveOrSleeping
                assertEquals(ReconnectOutcome.SkippedInactiveOrSleeping, controller.reconnectRunningNetworks())

                // 2. Active service with no running networks (persistent offline waiting) -> NoRunningNetworks
                assertTrue(controller.recoverFromSystemRestart(isAlwaysOnVpn = true))
                assertTrue(controller.serviceRunning.value)
                assertEquals(ReconnectOutcome.NoRunningNetworks, controller.reconnectRunningNetworks())

                // Bring network online and start instance
                onlineState.value = true
                assertTrue(controller.startServiceAndAwait(listOf(net)).isSuccess)
                withTimeout(2_000L) {
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running) {
                        delay(10L)
                    }
                }

                // 3. Concurrent reconnect while first is in flight -> AlreadyInFlight, first -> Reconnected
                blockNextStart.set(true)
                val firstReconnect = async { controller.reconnectRunningNetworks() }
                withTimeout(2_000L) { startEntered.await() }
                assertEquals(ReconnectOutcome.AlreadyInFlight, controller.reconnectRunningNetworks())
                allowStartProceed.complete(Unit)
                assertEquals(ReconnectOutcome.Reconnected, withTimeout(2_000L) { firstReconnect.await() })

                // 4. Sleeping -> SkippedInactiveOrSleeping
                sleepMonitor.screenInteractive = false
                elapsedMs.set(1_000L + 120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)
                assertEquals(ReconnectOutcome.SkippedInactiveOrSleeping, controller.reconnectRunningNetworks())
                sleepMonitor.screenInteractive = true
                controller.exitSleep()
                withTimeout(2_000L) {
                    while (controller.isSleeping.value || controller.lifecycleState.value != ServiceLifecycleState.Running) {
                        delay(10L)
                    }
                }

                // 5. All restarts fail (startedCount == 0 and runningConfigs empty) -> Failed
                failNextStart.set(true)
                assertEquals(ReconnectOutcome.Failed, controller.reconnectRunningNetworks())
                assertTrue(controller.serviceRunning.value)
                assertEquals(ServiceLifecycleState.Starting, controller.lifecycleState.value)
            } finally {
                if (!allowStartProceed.isCompleted) allowStartProceed.complete(Unit)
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
