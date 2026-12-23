package com.easytier.android.core.vpn

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnControllerLifecycleTest {

    private data class IpcEvent(val op: String, val threadName: String)

    private class TestHarness(initialOnline: Boolean = true) {
        val callerThreadName: String = Thread.currentThread().name
        val ioThreadName = "vpn-lifecycle-test-io"
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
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

        val sleepMonitor = object : ScreenSleepController {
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

            override fun currentSnapshot() = ScreenSleepSnapshot(
                screenInteractive = true,
                isCharging = false,
                isWirelessDebugging = false,
            )

            override fun refresh() = currentSnapshot()
        }

        val connectivityBridge = object : NetworkConnectivityMonitor.SystemBridge {
            private val lock = object : NetworkConnectivityMonitor.MulticastLockHandle {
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

        val serviceActions = object : VpnServiceActions {
            override fun startVpn(context: Context, spec: TunSpec) {
                events.add(IpcEvent("service.startVpn", Thread.currentThread().name))
            }

            override fun stopTun(context: Context) {
                events.add(IpcEvent("service.stopTun", Thread.currentThread().name))
                stopTunCount.incrementAndGet()
            }

            override fun startForeground(context: Context, text: String) {
                events.add(IpcEvent("service.startForeground", Thread.currentThread().name))
            }

            override fun stopForeground(context: Context) {
                events.add(IpcEvent("service.stopForeground", Thread.currentThread().name))
                stopForegroundCount.incrementAndGet()
            }
        }

        val controller: VpnController = VpnController(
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
            val callerIpcs = synchronized(events) {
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

    private fun sampleNetwork(name: String = "mesh-1"): SavedNetwork = SavedNetwork(
        id = name,
        enabled = true,
        config = NetworkConfig(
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
            val nonIoEvents = synchronized(harness.events) {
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

            val publicNet = sampleNetwork("pub").copy(
                config = NetworkConfig(networkName = "pub", networkingMethod = NetworkingMethod.PublicServer),
            )
            val standaloneNet = sampleNetwork("solo").copy(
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
}
