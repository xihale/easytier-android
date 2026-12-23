package com.easytier.android.core.vpn

import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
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
    fun `internet validation change triggers debounced onPhysicalNetworkChanged callback`() {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-validation-test-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val notifyCount = AtomicInteger(0)
            val notified = CountDownLatch(1)
            val bridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = false,
                        )

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle? = null
                }

            val monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {
                        notifyCount.incrementAndGet()
                        notified.countDown()
                    },
                    bridge = bridge,
                )

            monitor.start()
            monitor.putActiveNetworkForTest("wifi-captive", isWifi = true, isValidated = false)
            assertEquals(0, notifyCount.get())

            // Rapid duplicate validation/capability transitions should debounce into a single callback.
            monitor.handleCapabilitiesChanged("wifi-captive", isWifi = true, isValidated = true)
            monitor.handleCapabilitiesChanged("wifi-captive", isWifi = true, isValidated = false)
            monitor.handleCapabilitiesChanged("wifi-captive", isWifi = true, isValidated = true)

            assertTrue(notified.await(3, TimeUnit.SECONDS))
            Thread.sleep(500)
            assertEquals(1, notifyCount.get())

            monitor.stop()
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }
}
