package com.easytier.android.core.vpn

import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class NetworkConnectivityMonitorTest {
    @Test
    fun `constructor performs zero ConnectivityManager calls and updates hasPhysicalNetwork asynchronously`() {
        val callerThread = Thread.currentThread().name
        val gate = CountDownLatch(1)
        val refreshed = CountDownLatch(1)
        val queryCount = AtomicInteger(0)
        val queryThread = AtomicReference<String?>(null)

        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-test-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
                        gate.await(5, TimeUnit.SECONDS)
                        queryCount.incrementAndGet()
                        queryThread.set(Thread.currentThread().name)
                        refreshed.countDown()
                        return NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = false,
                            hasValidatedInternet = false,
                        )
                    }

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle? = null
                }

            val monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )

            // Constructor must not invoke ConnectivityManager synchronously on the caller thread.
            assertEquals(0, queryCount.get())
            assertTrue(monitor.hasPhysicalNetwork.value)

            gate.countDown()
            assertTrue(refreshed.await(5, TimeUnit.SECONDS))

            // Wait briefly for _hasPhysicalNetwork assignment right after querySystemConnectivity returns.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (monitor.hasPhysicalNetwork.value && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }

            assertEquals(1, queryCount.get())
            assertTrue(
                "Expected query to run on net-monitor-test-io, was ${queryThread.get()}",
                queryThread.get()?.startsWith("net-monitor-test-io") == true,
            )
            assertTrue(queryThread.get() != callerThread)
            assertFalse(monitor.hasPhysicalNetwork.value)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun `releases lockGuard before invoking register, unregister, query, and MulticastLock IPCs`() {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-lock-test-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            lateinit var monitor: NetworkConnectivityMonitor
            val lockViolations = mutableListOf<String>()
            val registerCalls = AtomicInteger(0)
            val unregisterCalls = AtomicInteger(0)
            val queryCalls = AtomicInteger(0)
            val acquireCalls = AtomicInteger(0)
            val releaseCalls = AtomicInteger(0)
            val held = AtomicBoolean(false)

            fun checkLockNotHeld(ipcName: String) {
                if (Thread.holdsLock(monitor.lockGuard)) {
                    synchronized(lockViolations) { lockViolations.add(ipcName) }
                }
            }

            val fakeLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean
                        get() {
                            checkLockNotHeld("MulticastLock.isHeld")
                            return held.get()
                        }

                    override fun acquire() {
                        checkLockNotHeld("MulticastLock.acquire")
                        held.set(true)
                        acquireCalls.incrementAndGet()
                    }

                    override fun release() {
                        checkLockNotHeld("MulticastLock.release")
                        held.set(false)
                        releaseCalls.incrementAndGet()
                    }
                }

            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
                        checkLockNotHeld("querySystemConnectivity")
                        queryCalls.incrementAndGet()
                        return NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )
                    }

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("registerNetworkCallback")
                        registerCalls.incrementAndGet()
                    }

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("unregisterNetworkCallback")
                        unregisterCalls.incrementAndGet()
                    }

                    override fun isScreenInteractive(): Boolean {
                        checkLockNotHeld("isScreenInteractive")
                        return true
                    }

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = fakeLock
                }

            monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )

            // Wait for initial async refresh to complete.
            executor.submit {}.get(5, TimeUnit.SECONDS)

            monitor.start()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)
            // Idempotent start() also triggers discovery burst and must not hold lockGuard.
            monitor.start()
            assertTrue(held.get())

            monitor.cancelDiscoveryBurst()
            assertFalse(held.get())

            monitor.triggerDiscoveryBurst()
            assertTrue(held.get())

            monitor.stop()
            assertFalse(held.get())

            assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
            assertEquals(1, registerCalls.get())
            assertEquals(1, unregisterCalls.get())
            assertTrue(queryCalls.get() >= 2)
            assertEquals(2, acquireCalls.get())
            assertEquals(2, releaseCalls.get())
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun `interleaving triggerDiscoveryBurst with cancelDiscoveryBurst releases multicast lock without holding lockGuard`() {
        runAcquireRaceScenario(
            concurrentInvalidation = { monitor, screenInteractive ->
                screenInteractive.set(false)
                monitor.cancelDiscoveryBurst()
            },
        ) { monitor, held, acquireCalls, releaseCalls, lockViolations ->
            assertFalse("MulticastLock leaked after concurrent cancelDiscoveryBurst", held.get())
            assertTrue(monitor.isMonitoring)
            assertEquals(1, acquireCalls.get())
            assertEquals(1, releaseCalls.get())
            assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
        }
    }

    @Test
    fun `interleaving triggerDiscoveryBurst with onLost cancels burst and releases multicast lock without holding lockGuard`() {
        runAcquireRaceScenario(
            concurrentInvalidation = { monitor, _ ->
                monitor.onNetworkLost("wifi-1")
            },
        ) { monitor, held, acquireCalls, releaseCalls, lockViolations ->
            assertFalse("MulticastLock leaked after concurrent Wi-Fi loss", held.get())
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertEquals(1, acquireCalls.get())
            assertEquals(1, releaseCalls.get())
            assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
        }
    }

    @Test
    fun `interleaving triggerDiscoveryBurst with stop releases multicast lock without holding lockGuard`() {
        runAcquireRaceScenario(
            concurrentInvalidation = { monitor, _ ->
                monitor.stop()
            },
        ) { monitor, held, acquireCalls, releaseCalls, lockViolations ->
            assertFalse("MulticastLock leaked after concurrent stop", held.get())
            assertFalse(monitor.isMonitoring)
            assertEquals(1, acquireCalls.get())
            assertEquals(1, releaseCalls.get())
            assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
        }
    }

    @Test
    fun `rapid screen-off then screen-on keeps newer burst lock held`() {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-rapid-toggle-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val monitorRef = AtomicReference<NetworkConnectivityMonitor?>(null)
            val lockViolations = mutableListOf<String>()
            val screenInteractive = AtomicBoolean(true)
            val held = AtomicBoolean(false)
            val acquireCalls = AtomicInteger(0)
            val releaseCalls = AtomicInteger(0)
            val acquireEntered = CountDownLatch(1)
            val allowAcquireToFinish = CountDownLatch(1)

            fun checkLockNotHeld(ipcName: String) {
                val guard = monitorRef.get()?.lockGuard ?: return
                if (Thread.holdsLock(guard)) {
                    synchronized(lockViolations) { lockViolations.add(ipcName) }
                }
            }

            val fakeLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean
                        get() {
                            checkLockNotHeld("MulticastLock.isHeld")
                            return held.get()
                        }

                    override fun acquire() {
                        checkLockNotHeld("MulticastLock.acquire")
                        acquireCalls.incrementAndGet()
                        acquireEntered.countDown()
                        assertTrue(allowAcquireToFinish.await(5, TimeUnit.SECONDS))
                        held.set(true)
                    }

                    override fun release() {
                        checkLockNotHeld("MulticastLock.release")
                        held.set(false)
                        releaseCalls.incrementAndGet()
                    }
                }

            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
                        checkLockNotHeld("querySystemConnectivity")
                        return NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )
                    }

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("registerNetworkCallback")
                    }

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("unregisterNetworkCallback")
                    }

                    override fun isScreenInteractive(): Boolean {
                        checkLockNotHeld("isScreenInteractive")
                        return screenInteractive.get()
                    }

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle {
                        checkLockNotHeld("createMulticastLock")
                        return fakeLock
                    }
                }

            val monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                ).also { monitorRef.set(it) }
            executor.submit {}.get(5, TimeUnit.SECONDS)

            monitor.start()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)

            val firstTrigger =
                Thread({ monitor.triggerDiscoveryBurst() }, "burst-trigger-1").apply { start() }
            assertTrue("Timed out waiting for acquire() to start", acquireEntered.await(5, TimeUnit.SECONDS))

            val screenOffCancel =
                Thread(
                    {
                        screenInteractive.set(false)
                        monitor.cancelDiscoveryBurst()
                    },
                    "burst-cancel",
                ).apply { start() }
            awaitThreadBlocked(screenOffCancel)

            val screenOnTrigger =
                Thread(
                    {
                        screenInteractive.set(true)
                        monitor.triggerDiscoveryBurst()
                    },
                    "burst-trigger-2",
                ).apply { start() }
            awaitThreadBlocked(screenOnTrigger)

            allowAcquireToFinish.countDown()
            firstTrigger.join(5_000)
            screenOffCancel.join(5_000)
            screenOnTrigger.join(5_000)
            assertFalse(firstTrigger.isAlive)
            assertFalse(screenOffCancel.isAlive)
            assertFalse(screenOnTrigger.isAlive)

            assertTrue("Newer burst lock should remain held after rapid screen-off/screen-on", held.get())
            assertEquals(1, acquireCalls.get())
            assertEquals(0, releaseCalls.get())
            assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `stale burst expiry does not clear newer burst and newer burst releases after discovery window`() =
        runTest {
            val held = AtomicBoolean(false)
            val acquireCalls = AtomicInteger(0)
            val releaseCalls = AtomicInteger(0)
            val fakeLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean get() = held.get()

                    override fun acquire() {
                        held.set(true)
                        acquireCalls.incrementAndGet()
                    }

                    override fun release() {
                        held.set(false)
                        releaseCalls.incrementAndGet()
                    }
                }
            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = fakeLock
                }

            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            runCurrent()

            monitor.start()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)

            monitor.triggerDiscoveryBurst()
            assertTrue(held.get())
            assertEquals(1, acquireCalls.get())

            advanceTimeBy(10_000L)
            runCurrent()
            assertTrue(held.get())

            // Start a newer burst (generation 2); stale generation 1 expiry must not release it.
            monitor.triggerDiscoveryBurst()
            monitor.expireDiscoveryBurst(1L)
            assertTrue(held.get())
            assertEquals(0, releaseCalls.get())

            // 16s since first burst, 6s since second burst -> still held.
            advanceTimeBy(6_000L)
            runCurrent()
            assertTrue(held.get())

            // Full 15s since second burst -> automatically released.
            advanceTimeBy(9_001L)
            runCurrent()
            assertFalse(held.get())
            assertEquals(1, releaseCalls.get())
        }

    private fun runAcquireRaceScenario(
        concurrentInvalidation: (NetworkConnectivityMonitor, AtomicBoolean) -> Unit,
        assertions: (
            monitor: NetworkConnectivityMonitor,
            held: AtomicBoolean,
            acquireCalls: AtomicInteger,
            releaseCalls: AtomicInteger,
            lockViolations: List<String>,
        ) -> Unit,
    ) {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-race-test-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val monitorRef = AtomicReference<NetworkConnectivityMonitor?>(null)
            val lockViolations = mutableListOf<String>()
            val screenInteractive = AtomicBoolean(true)
            val held = AtomicBoolean(false)
            val acquireCalls = AtomicInteger(0)
            val releaseCalls = AtomicInteger(0)
            val acquireEntered = CountDownLatch(1)
            val allowAcquireToFinish = CountDownLatch(1)

            fun checkLockNotHeld(ipcName: String) {
                val guard = monitorRef.get()?.lockGuard ?: return
                if (Thread.holdsLock(guard)) {
                    synchronized(lockViolations) { lockViolations.add(ipcName) }
                }
            }

            val fakeLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean
                        get() {
                            checkLockNotHeld("MulticastLock.isHeld")
                            return held.get()
                        }

                    override fun acquire() {
                        checkLockNotHeld("MulticastLock.acquire")
                        acquireCalls.incrementAndGet()
                        acquireEntered.countDown()
                        assertTrue(allowAcquireToFinish.await(5, TimeUnit.SECONDS))
                        held.set(true)
                    }

                    override fun release() {
                        checkLockNotHeld("MulticastLock.release")
                        held.set(false)
                        releaseCalls.incrementAndGet()
                    }
                }

            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
                        checkLockNotHeld("querySystemConnectivity")
                        return NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )
                    }

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("registerNetworkCallback")
                    }

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
                        checkLockNotHeld("unregisterNetworkCallback")
                    }

                    override fun isScreenInteractive(): Boolean {
                        checkLockNotHeld("isScreenInteractive")
                        return screenInteractive.get()
                    }

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle {
                        checkLockNotHeld("createMulticastLock")
                        return fakeLock
                    }
                }

            val monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                ).also { monitorRef.set(it) }
            executor.submit {}.get(5, TimeUnit.SECONDS)

            monitor.start()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)

            val triggerThread =
                Thread({ monitor.triggerDiscoveryBurst() }, "burst-trigger").apply { start() }
            assertTrue("Timed out waiting for acquire() to start", acquireEntered.await(5, TimeUnit.SECONDS))

            val invalidationThread =
                Thread(
                    { concurrentInvalidation(monitor, screenInteractive) },
                    "burst-invalidate",
                ).apply { start() }
            awaitThreadBlocked(invalidationThread)

            allowAcquireToFinish.countDown()
            triggerThread.join(5_000)
            invalidationThread.join(5_000)
            assertFalse(triggerThread.isAlive)
            assertFalse(invalidationThread.isAlive)

            assertions(monitor, held, acquireCalls, releaseCalls, lockViolations)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    private fun awaitThreadBlocked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertEquals("Expected ${thread.name} to block on multicastIpcGuard", Thread.State.BLOCKED, thread.state)
    }
}
