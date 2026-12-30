package com.easytier.android.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowVpnService
import org.robolectric.util.ReflectionHelpers
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkConnectivityMonitorTest {
    @Implements(ConnectivityManager::class)
    class RecordingConnectivityManagerShadow : ShadowConnectivityManager() {
        val defaultCallbackCalls = AtomicInteger(0)
        val requestCallbackCalls = AtomicInteger(0)
        val lastRequest = AtomicReference<NetworkRequest?>(null)
        val capabilitiesQueryCounts = ConcurrentHashMap<Network, AtomicInteger>()

        @Implementation
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback) {
            defaultCallbackCalls.incrementAndGet()
            super.registerDefaultNetworkCallback(networkCallback)
        }

        @Implementation
        override fun registerNetworkCallback(
            request: NetworkRequest,
            networkCallback: ConnectivityManager.NetworkCallback,
        ) {
            requestCallbackCalls.incrementAndGet()
            lastRequest.set(request)
            super.registerNetworkCallback(request, networkCallback)
        }

        @Implementation
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities? {
            if (network != null) {
                capabilitiesQueryCounts.computeIfAbsent(network) { AtomicInteger(0) }.incrementAndGet()
            }
            return super.getNetworkCapabilities(network)
        }
    }

    private class FakeMulticastLock : NetworkConnectivityMonitor.MulticastLockHandle {
        val held = AtomicBoolean(false)
        val acquireCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)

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

    private class RecordingBridge(
        var systemSnapshot: NetworkConnectivityMonitor.ConnectivitySnapshot =
            NetworkConnectivityMonitor.ConnectivitySnapshot(
                hasPhysicalNetwork = true,
                hasValidatedInternet = true,
            ),
        var screenInteractive: Boolean = true,
        val lock: FakeMulticastLock = FakeMulticastLock(),
        var registerPhysicalFallbackResult: Boolean = true,
    ) : NetworkConnectivityMonitor.SystemBridge {
        var registeredCallback: ConnectivityManager.NetworkCallback? = null
        var physicalFallbackCallback: ConnectivityManager.NetworkCallback? = null
        val queryCalls = AtomicInteger(0)
        val registerCalls = AtomicInteger(0)
        val unregisterCalls = AtomicInteger(0)
        val registerPhysicalFallbackCalls = AtomicInteger(0)
        val unregisterPhysicalFallbackCalls = AtomicInteger(0)
        val screenInteractiveCalls = AtomicInteger(0)

        override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
            queryCalls.incrementAndGet()
            return systemSnapshot
        }

        override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            registerCalls.incrementAndGet()
            registeredCallback = callback
        }

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            unregisterCalls.incrementAndGet()
            if (registeredCallback === callback) {
                registeredCallback = null
            }
        }

        override fun registerPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback): Boolean {
            registerPhysicalFallbackCalls.incrementAndGet()
            if (!registerPhysicalFallbackResult) return false
            physicalFallbackCallback = callback
            return true
        }

        override fun unregisterPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback) {
            unregisterPhysicalFallbackCalls.incrementAndGet()
            if (physicalFallbackCallback === callback) {
                physicalFallbackCallback = null
            }
        }

        override fun isScreenInteractive(): Boolean {
            screenInteractiveCalls.incrementAndGet()
            return screenInteractive
        }

        override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
    }

    private fun capabilities(
        transports: List<Int>,
        caps: List<Int>,
    ): NetworkCapabilities {
        val nc = ShadowNetworkCapabilities.newInstance()
        val shadow = Shadows.shadowOf(nc)
        shadow.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        transports.forEach { shadow.addTransportType(it) }
        caps.forEach { shadow.addCapability(it) }
        return nc
    }

    private fun physicalWifiCaps(validated: Boolean = true): NetworkCapabilities =
        capabilities(
            transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
            caps =
                buildList {
                    add(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    add(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    if (validated) add(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                },
        )

    private fun physicalCellCaps(validated: Boolean = true): NetworkCapabilities =
        capabilities(
            transports = listOf(NetworkCapabilities.TRANSPORT_CELLULAR),
            caps =
                buildList {
                    add(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    add(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    if (validated) add(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                },
        )

    private fun vpnCaps(
        includeNotVpn: Boolean = false,
        includeTransportVpn: Boolean = true,
    ): NetworkCapabilities =
        capabilities(
            transports =
                if (includeTransportVpn) {
                    listOf(NetworkCapabilities.TRANSPORT_VPN)
                } else {
                    listOf(NetworkCapabilities.TRANSPORT_WIFI)
                },
            caps =
                buildList {
                    add(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    add(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (includeNotVpn) add(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                },
        )

    private fun linkAddress(
        ip: String,
        prefixLength: Int,
    ): LinkAddress =
        ReflectionHelpers.callConstructor(
            LinkAddress::class.java,
            ReflectionHelpers.ClassParameter.from(InetAddress::class.java, InetAddress.getByName(ip)),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, prefixLength),
        )

    private fun defaultRoute(
        gatewayIp: String,
        iface: String,
    ): RouteInfo {
        val gateway = InetAddress.getByName(gatewayIp)
        val anyDest =
            if (gateway.address.size == 4) {
                InetAddress.getByName("0.0.0.0")
            } else {
                InetAddress.getByName("::")
            }
        val prefix =
            ReflectionHelpers.callConstructor(
                IpPrefix::class.java,
                ReflectionHelpers.ClassParameter.from(InetAddress::class.java, anyDest),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            )
        return ReflectionHelpers.callConstructor(
            RouteInfo::class.java,
            ReflectionHelpers.ClassParameter.from(IpPrefix::class.java, prefix),
            ReflectionHelpers.ClassParameter.from(InetAddress::class.java, gateway),
            ReflectionHelpers.ClassParameter.from(String::class.java, iface),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, RouteInfo.RTN_UNICAST),
        )
    }

    private fun buildLinkProperties(
        iface: String = "wlan0",
        addresses: List<Pair<String, Int>> =
            listOf(
                "192.168.1.42" to 24,
                "2001:db8:abcd:0001:1111:2222:3333:4444" to 64,
                "fe80::1234" to 64,
            ),
        defaultGateways: List<String> = listOf("192.168.1.1", "fe80::1"),
    ): LinkProperties =
        LinkProperties().apply {
            interfaceName = iface
            setLinkAddresses(addresses.map { (ip, prefix) -> linkAddress(ip, prefix) })
            defaultGateways.forEach { gw -> addRoute(defaultRoute(gw, iface)) }
        }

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
            val monitorRef = AtomicReference<NetworkConnectivityMonitor?>(null)
            val lockViolations = mutableListOf<String>()
            val registerCalls = AtomicInteger(0)
            val unregisterCalls = AtomicInteger(0)
            val queryCalls = AtomicInteger(0)
            val acquireCalls = AtomicInteger(0)
            val releaseCalls = AtomicInteger(0)
            val held = AtomicBoolean(false)

            fun checkLockNotHeld(ipcName: String) {
                val current = monitorRef.get() ?: return
                if (Thread.holdsLock(current.lockGuard)) {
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

            val monitor =
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                ).also { monitorRef.set(it) }

            // Wait for initial async refresh to complete.
            executor.submit {}.get(5, TimeUnit.SECONDS)

            monitor.start()
            monitor.querySnapshot()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)
            // Idempotent start() also triggers discovery burst and must not hold lockGuard.
            monitor.start()
            assertTrue(held.get())

            monitor.cancelDiscoveryBurst()
            executor.submit {}.get(5, TimeUnit.SECONDS)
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
    @Config(shadows = [RecordingConnectivityManagerShadow::class])
    fun `AndroidSystemBridge uses registerDefaultNetworkCallback instead of registerNetworkCallback`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm =
            org.robolectric.shadow.api.Shadow
                .extract<RecordingConnectivityManagerShadow>(cm)

        val bridge = NetworkConnectivityMonitor.AndroidSystemBridge(context)
        val callback = object : ConnectivityManager.NetworkCallback() {}

        bridge.registerNetworkCallback(callback)

        assertEquals(1, shadowCm.defaultCallbackCalls.get())
        assertEquals(0, shadowCm.requestCallbackCalls.get())
        assertTrue(shadowCm.networkCallbacks.contains(callback))

        bridge.unregisterNetworkCallback(callback)
        assertFalse(shadowCm.networkCallbacks.contains(callback))
    }

    @Test
    fun `AndroidSystemBridge querySystemConnectivity rejects VPN activeNetwork lacking NOT_VPN or with TRANSPORT_VPN`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm = Shadows.shadowOf(cm)
        val bridge = NetworkConnectivityMonitor.AndroidSystemBridge(context)

        val activeNet = requireNotNull(cm.activeNetwork)

        // 1. Active VPN without NET_CAPABILITY_NOT_VPN -> must report false.
        shadowCm.setNetworkCapabilities(activeNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))

        val vpnSnap = bridge.querySystemConnectivity()
        assertFalse(vpnSnap.hasPhysicalNetwork)
        assertFalse(vpnSnap.hasValidatedInternet)

        // 2. Active network missing NOT_VPN even without TRANSPORT_VPN -> must report false.
        shadowCm.setNetworkCapabilities(
            activeNet,
            vpnCaps(includeNotVpn = false, includeTransportVpn = false),
        )

        assertFalse(bridge.querySystemConnectivity().hasPhysicalNetwork)

        // 3. Active network carrying TRANSPORT_VPN even if NOT_VPN is set -> must report false.
        shadowCm.setNetworkCapabilities(
            activeNet,
            vpnCaps(includeNotVpn = true, includeTransportVpn = true),
        )

        assertFalse(bridge.querySystemConnectivity().hasPhysicalNetwork)

        // 4. Physical Wi-Fi with INTERNET + NOT_VPN + VALIDATED -> must report true.
        shadowCm.setNetworkCapabilities(activeNet, physicalWifiCaps(validated = true))

        val wifiSnap = bridge.querySystemConnectivity()
        assertTrue(wifiSnap.hasPhysicalNetwork)
        assertTrue(wifiSnap.hasValidatedInternet)
    }

    @Test
    fun `AndroidSystemBridge querySystemConnectivity detects underlying physical network when activeNetwork is another VPN`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm = Shadows.shadowOf(cm)
        val bridge = NetworkConnectivityMonitor.AndroidSystemBridge(context)

        val vpnNet = requireNotNull(cm.activeNetwork)
        shadowCm.setNetworkCapabilities(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))

        val physicalWifi = ShadowNetwork.newInstance(901)
        shadowCm.addNetwork(physicalWifi, null)
        shadowCm.setNetworkCapabilities(physicalWifi, physicalWifiCaps(validated = true))

        val snap = bridge.querySystemConnectivity()
        assertTrue(snap.hasPhysicalNetwork)
        assertTrue(snap.hasValidatedInternet)
    }

    @Test
    fun `non-default and VPN-only callbacks do not trigger onPhysicalNetworkChanged or MulticastLock`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = false,
                            hasValidatedInternet = false,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            // VPN-only default network lacking NOT_VPN: must not trigger notify or multicast lock.
            val vpnNet = ShadowNetwork.newInstance(200)
            callback.onAvailable(vpnNet)
            callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            callback.onLinkPropertiesChanged(vpnNet, buildLinkProperties(iface = "tun0"))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(0, notifyCount.get())
            assertEquals(0, bridge.lock.acquireCalls.get())
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasPhysicalNetwork)

            // Establish active physical Wi-Fi default network.
            val wifiNet = ShadowNetwork.newInstance(201)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
            callback.onLinkPropertiesChanged(wifiNet, buildLinkProperties(iface = "wlan0"))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            val acquiresAfterWifi = bridge.lock.acquireCalls.get()
            assertEquals(1, acquiresAfterWifi)

            // Non-default / VPN callbacks while Wi-Fi is active must be ignored.
            val otherNet = ShadowNetwork.newInstance(202)
            callback.onAvailable(otherNet)
            callback.onCapabilitiesChanged(otherNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            callback.onLinkPropertiesChanged(otherNet, buildLinkProperties(iface = "rmnet_data0"))
            callback.onLost(otherNet)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            assertEquals(acquiresAfterWifi, bridge.lock.acquireCalls.get())
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)

            monitor.stop()
        }

    @Test
    fun `VPN default network falls back to querySystemConnectivity instead of falsely reporting offline`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val vpnNet = ShadowNetwork.newInstance(250)
            callback.onAvailable(vpnNet)
            callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            callback.onLinkPropertiesChanged(vpnNet, buildLinkProperties(iface = "tun0"))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(0, notifyCount.get())
            assertEquals(0, bridge.lock.acquireCalls.get())
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)
            assertTrue(monitor.querySnapshot().hasValidatedInternet)

            // When the underlying physical network truly disappears behind the VPN, report offline via fallback callback.
            val fallbackCallback = requireNotNull(bridge.physicalFallbackCallback)
            val physNet = ShadowNetwork.newInstance(251)
            fallbackCallback.onCapabilitiesChanged(physNet, physicalWifiCaps(validated = true))
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)

            fallbackCallback.onLost(physNet)
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasPhysicalNetwork)

            monitor.stop()
        }

    @Test
    fun `repeated VPN callbacks and querySnapshot calls trigger at most one fallback querySystemConnectivity seed`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)
            val queriesBeforeVpn = bridge.queryCalls.get()

            val vpnNet = ShadowNetwork.newInstance(260)
            callback.onAvailable(vpnNet)
            callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            runCurrent()

            val queriesAfterSeed = bridge.queryCalls.get() - queriesBeforeVpn
            assertEquals("Expected exactly one initial async seed query on entering VPN fallback", 1, queriesAfterSeed)
            assertEquals(1, bridge.registerPhysicalFallbackCalls.get())
            assertNotNull(bridge.physicalFallbackCallback)
            assertTrue(monitor.hasPhysicalNetwork.value)

            // 10 repeated VPN capability callbacks + 5 querySnapshot() calls must issue 0 additional queries.
            repeat(10) {
                callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            }
            repeat(5) {
                val snap = monitor.querySnapshot()
                assertTrue(snap.hasPhysicalNetwork)
                assertTrue(snap.hasValidatedInternet)
            }
            runCurrent()

            assertEquals(
                "Repeated VPN callbacks and querySnapshot() calls must not invoke querySystemConnectivity()",
                queriesBeforeVpn + 1,
                bridge.queryCalls.get(),
            )
            assertEquals(1, bridge.registerPhysicalFallbackCalls.get())
            assertEquals(0, notifyCount.get())
            assertEquals(0, bridge.lock.acquireCalls.get())

            monitor.stop()
            assertEquals(1, bridge.unregisterPhysicalFallbackCalls.get())
        }

    @Test
    fun `physicalFallbackCallback tracks physical loss and recovery and unregisters on physical default or stop`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = false,
                            hasValidatedInternet = false,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val vpnNet = ShadowNetwork.newInstance(270)
            callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            runCurrent()

            val fallbackCallback = requireNotNull(bridge.physicalFallbackCallback)
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasPhysicalNetwork)

            // Underlying unvalidated Wi-Fi appears -> hasPhysical true, hasValidated false, zero notify/multicast lock.
            val wifiNet = ShadowNetwork.newInstance(271)
            fallbackCallback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = false))
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertEquals(
                NetworkConnectivityMonitor.ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = false),
                monitor.querySnapshot(),
            )
            assertEquals(0, notifyCount.get())
            assertEquals(0, bridge.lock.acquireCalls.get())

            // Underlying validated cellular appears alongside Wi-Fi -> hasValidated becomes true.
            val cellNet = ShadowNetwork.newInstance(272)
            fallbackCallback.onCapabilitiesChanged(cellNet, physicalCellCaps(validated = true))
            assertEquals(
                NetworkConnectivityMonitor.ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = true),
                monitor.querySnapshot(),
            )

            // Cellular lost -> still online via unvalidated Wi-Fi.
            fallbackCallback.onLost(cellNet)
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertEquals(
                NetworkConnectivityMonitor.ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = false),
                monitor.querySnapshot(),
            )

            // Wi-Fi loses INTERNET capability -> offline.
            val noInternetWifi =
                capabilities(
                    transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
                    caps = listOf(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            fallbackCallback.onCapabilitiesChanged(wifiNet, noInternetWifi)
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertEquals(
                NetworkConnectivityMonitor.ConnectivitySnapshot(hasPhysicalNetwork = false, hasValidatedInternet = false),
                monitor.querySnapshot(),
            )

            // Physical Wi-Fi recovers via fallback callback -> online again, still no notify or multicast lock.
            fallbackCallback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertEquals(
                NetworkConnectivityMonitor.ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = true),
                monitor.querySnapshot(),
            )
            assertEquals(0, notifyCount.get())
            assertEquals(0, bridge.lock.acquireCalls.get())

            // Physical default network returns -> fallback callback must be unregistered.
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            assertEquals(1, bridge.unregisterPhysicalFallbackCalls.get())
            assertEquals(null, bridge.physicalFallbackCallback)

            // Re-enter VPN fallback when default becomes VPN again, then stop() must unregister fallback callback.
            callback.onCapabilitiesChanged(wifiNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            assertEquals(2, bridge.registerPhysicalFallbackCalls.get())
            assertNotNull(bridge.physicalFallbackCallback)

            monitor.stop()
            assertEquals(2, bridge.unregisterPhysicalFallbackCalls.get())
            assertEquals(null, bridge.physicalFallbackCallback)
        }

    @Test
    fun `failed registerPhysicalFallbackCallback keeps cached seed snapshot safely without throwing`() =
        runTest {
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = false,
                        ),
                    registerPhysicalFallbackResult = false,
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)
            val queriesBeforeVpn = bridge.queryCalls.get()

            val vpnNet = ShadowNetwork.newInstance(280)
            callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            runCurrent()

            assertEquals(1, bridge.registerPhysicalFallbackCalls.get())
            assertEquals(null, bridge.physicalFallbackCallback)
            assertEquals(queriesBeforeVpn + 1, bridge.queryCalls.get())

            // Repeated VPN callbacks and snapshot queries use cached seed snapshot with zero extra queries.
            repeat(5) {
                callback.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
                val snap = monitor.querySnapshot()
                assertTrue(snap.hasPhysicalNetwork)
                assertFalse(snap.hasValidatedInternet)
            }
            assertEquals(queriesBeforeVpn + 1, bridge.queryCalls.get())

            monitor.stop()
            assertEquals(0, bridge.unregisterPhysicalFallbackCalls.get())
        }

    @Test
    fun `VPN fallback registration releases lockGuard and unregisters immediately on concurrent stop or physical default`() {
        fun runConcurrentRace(concurrentAction: (NetworkConnectivityMonitor) -> Unit) {
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "net-monitor-fallback-race-io")
                }
            val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
            try {
                val monitorRef = AtomicReference<NetworkConnectivityMonitor?>(null)
                val lockViolations = mutableListOf<String>()
                val registerEntered = CountDownLatch(1)
                val allowRegisterToFinish = CountDownLatch(1)
                val registerCalls = AtomicInteger(0)
                val unregisterCalls = AtomicInteger(0)

                fun checkLockNotHeld(ipcName: String) {
                    val current = monitorRef.get() ?: return
                    if (Thread.holdsLock(current.lockGuard)) {
                        synchronized(lockViolations) { lockViolations.add(ipcName) }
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

                        override fun registerPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback): Boolean {
                            checkLockNotHeld("registerPhysicalFallbackCallback")
                            registerCalls.incrementAndGet()
                            registerEntered.countDown()
                            assertTrue(allowRegisterToFinish.await(5, TimeUnit.SECONDS))
                            return true
                        }

                        override fun unregisterPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback) {
                            checkLockNotHeld("unregisterPhysicalFallbackCallback")
                            unregisterCalls.incrementAndGet()
                        }

                        override fun isScreenInteractive(): Boolean {
                            checkLockNotHeld("isScreenInteractive")
                            return true
                        }

                        override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle? = null
                    }

                val monitor =
                    NetworkConnectivityMonitor(
                        scope = scope,
                        onPhysicalNetworkChanged = {},
                        bridge = bridge,
                    ).also { monitorRef.set(it) }
                executor.submit {}.get(5, TimeUnit.SECONDS)
                monitor.start()

                val vpnThread =
                    Thread(
                        {
                            monitor.handleCapabilitiesChanged(
                                key = "vpn-race",
                                isWifi = false,
                                isValidated = false,
                                isPhysical = false,
                            )
                        },
                        "vpn-fallback-enter",
                    ).apply { start() }

                assertTrue("Timed out waiting for registerPhysicalFallbackCallback", registerEntered.await(5, TimeUnit.SECONDS))

                val raceThread = Thread({ concurrentAction(monitor) }, "vpn-fallback-race").apply { start() }
                raceThread.join(5_000)
                assertFalse("Concurrent action blocked on lockGuard during registerPhysicalFallbackCallback", raceThread.isAlive)

                allowRegisterToFinish.countDown()
                vpnThread.join(5_000)
                assertFalse(vpnThread.isAlive)
                executor.submit {}.get(5, TimeUnit.SECONDS)

                assertEquals("IPCs executed while holding lockGuard: $lockViolations", emptyList<String>(), lockViolations)
                assertEquals(1, registerCalls.get())
                assertEquals(1, unregisterCalls.get())
                monitor.stop()
            } finally {
                scope.cancel()
                executor.shutdownNow()
            }
        }

        // Case 1: stop() arrives while registerPhysicalFallbackCallback is in flight.
        runConcurrentRace { monitor -> monitor.stop() }

        // Case 2: physical default network arrives while registerPhysicalFallbackCallback is in flight.
        runConcurrentRace { monitor ->
            monitor.handleCapabilitiesChanged(
                key = "wifi-default",
                isWifi = true,
                isValidated = true,
                isPhysical = true,
            )
            assertTrue(monitor.hasPhysicalNetwork.value)
        }
    }

    @Test
    @Config(shadows = [RecordingConnectivityManagerShadow::class])
    fun `AndroidSystemBridge querySystemConnectivity skips active network in allNetworks and queries active capabilities once`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm =
            org.robolectric.shadow.api.Shadow
                .extract<RecordingConnectivityManagerShadow>(cm)
        val bridge = NetworkConnectivityMonitor.AndroidSystemBridge(context)

        val activeVpn = requireNotNull(cm.activeNetwork)
        shadowCm.setNetworkCapabilities(activeVpn, vpnCaps(includeNotVpn = false, includeTransportVpn = true))

        val physicalWifi = ShadowNetwork.newInstance(902)
        shadowCm.addNetwork(physicalWifi, null)
        shadowCm.setNetworkCapabilities(physicalWifi, physicalWifiCaps(validated = true))

        shadowCm.capabilitiesQueryCounts.clear()
        val snap = bridge.querySystemConnectivity()

        assertTrue(snap.hasPhysicalNetwork)
        assertTrue(snap.hasValidatedInternet)
        assertEquals(
            "Expected getNetworkCapabilities(active) to be called exactly once",
            1,
            shadowCm.capabilitiesQueryCounts[activeVpn]?.get() ?: 0,
        )
        assertEquals(
            1,
            shadowCm.capabilitiesQueryCounts[physicalWifi]?.get() ?: 0,
        )
    }

    @Test
    @Config(shadows = [RecordingConnectivityManagerShadow::class])
    fun `AndroidSystemBridge registerPhysicalFallbackCallback requests INTERNET and NOT_VPN and unregisters cleanly`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm =
            org.robolectric.shadow.api.Shadow
                .extract<RecordingConnectivityManagerShadow>(cm)
        val bridge = NetworkConnectivityMonitor.AndroidSystemBridge(context)
        val callback = object : ConnectivityManager.NetworkCallback() {}

        assertTrue(bridge.registerPhysicalFallbackCallback(callback))
        assertEquals(0, shadowCm.defaultCallbackCalls.get())
        assertEquals(1, shadowCm.requestCallbackCalls.get())
        val request = requireNotNull(shadowCm.lastRequest.get())
        assertTrue(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertTrue(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        assertTrue(shadowCm.networkCallbacks.contains(callback))

        bridge.unregisterPhysicalFallbackCallback(callback)
        assertFalse(shadowCm.networkCallbacks.contains(callback))
    }

    @Test
    fun `rotating temporary IPv6 host bits on same prefix64 does not change fingerprint or trigger notify or multicast lock`() =
        runTest {
            val lpInitial =
                buildLinkProperties(
                    iface = "wlan0",
                    addresses =
                        listOf(
                            "192.168.1.42" to 24,
                            "2001:db8:abcd:0001:1111:2222:3333:4444" to 64,
                            "2001:db8:abcd:0001::100" to 128,
                            "fe80::1234" to 64,
                            "fd00:1234::1" to 64,
                        ),
                    defaultGateways = listOf("192.168.1.1", "fe80::1"),
                )
            val lpRotated =
                buildLinkProperties(
                    iface = "wlan0",
                    addresses =
                        listOf(
                            "192.168.1.42" to 24,
                            "2001:db8:abcd:0001:9999:8888:7777:6666" to 64,
                            "2001:db8:abcd:0001::999" to 128,
                            "fe80::5678" to 64,
                            "fd00:1234::999" to 64,
                        ),
                    defaultGateways = listOf("192.168.1.1", "fe80::1"),
                )

            assertEquals(
                NetworkConnectivityMonitor.computeRouteFingerprint(lpInitial),
                NetworkConnectivityMonitor.computeRouteFingerprint(lpRotated),
            )

            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val wifiNet = ShadowNetwork.newInstance(300)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
            callback.onLinkPropertiesChanged(wifiNet, lpInitial)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            assertEquals(1, bridge.lock.acquireCalls.get())

            // Rotate temporary IPv6 privacy addresses repeatedly: zero notify, zero multicast lock acquisitions.
            monitor.cancelDiscoveryBurst()
            callback.onLinkPropertiesChanged(wifiNet, lpRotated)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            assertEquals(1, bridge.lock.acquireCalls.get())
            assertFalse(bridge.lock.isHeld)

            monitor.stop()
        }

    @Test
    fun `changing IPv4 address, IPv6 prefix64, interface name, or default gateway triggers onPhysicalNetworkChanged`() =
        runTest {
            val baseLp = buildLinkProperties()
            val changedIpv4Lp =
                buildLinkProperties(
                    addresses =
                        listOf(
                            "192.168.1.99" to 24,
                            "2001:db8:abcd:0001:1111:2222:3333:4444" to 64,
                            "fe80::1234" to 64,
                        ),
                )
            val changedIpv6PrefixLp =
                buildLinkProperties(
                    addresses =
                        listOf(
                            "192.168.1.99" to 24,
                            "2001:db8:abcd:0002:1111:2222:3333:4444" to 64,
                            "fe80::1234" to 64,
                        ),
                )
            val changedIfaceLp =
                buildLinkProperties(
                    iface = "wlan1",
                    addresses =
                        listOf(
                            "192.168.1.99" to 24,
                            "2001:db8:abcd:0002:1111:2222:3333:4444" to 64,
                            "fe80::1234" to 64,
                        ),
                )
            val changedGatewayLp =
                buildLinkProperties(
                    iface = "wlan1",
                    addresses =
                        listOf(
                            "192.168.1.99" to 24,
                            "2001:db8:abcd:0002:1111:2222:3333:4444" to 64,
                            "fe80::1234" to 64,
                        ),
                    defaultGateways = listOf("192.168.1.254", "fe80::1"),
                )

            assertNotEquals(
                NetworkConnectivityMonitor.computeRouteFingerprint(baseLp),
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIpv4Lp),
            )
            assertNotEquals(
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIpv4Lp),
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIpv6PrefixLp),
            )
            assertNotEquals(
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIpv6PrefixLp),
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIfaceLp),
            )
            assertNotEquals(
                NetworkConnectivityMonitor.computeRouteFingerprint(changedIfaceLp),
                NetworkConnectivityMonitor.computeRouteFingerprint(changedGatewayLp),
            )

            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val wifiNet = ShadowNetwork.newInstance(400)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
            callback.onLinkPropertiesChanged(wifiNet, baseLp)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())

            // 1. IPv4 change
            callback.onLinkPropertiesChanged(wifiNet, changedIpv4Lp)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(2, notifyCount.get())

            // 2. IPv6 /64 prefix change
            callback.onLinkPropertiesChanged(wifiNet, changedIpv6PrefixLp)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(3, notifyCount.get())

            // 3. Interface name change
            callback.onLinkPropertiesChanged(wifiNet, changedIfaceLp)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(4, notifyCount.get())

            // 4. Default gateway change
            callback.onLinkPropertiesChanged(wifiNet, changedGatewayLp)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(5, notifyCount.get())

            monitor.stop()
        }

    @Test
    fun `Wi-Fi to cellular default handoff notifies after debounce and releases MulticastLock`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val wifiNet = ShadowNetwork.newInstance(500)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            assertTrue(bridge.lock.isHeld)

            // Handoff to cellular default network without prior onLost(wifiNet).
            val cellNet = ShadowNetwork.newInstance(501)
            callback.onAvailable(cellNet)
            callback.onCapabilitiesChanged(cellNet, physicalCellCaps())
            runCurrent()

            // MulticastLock must be released on IO scope immediately on switching away from Wi-Fi.
            assertFalse(bridge.lock.isHeld)
            assertEquals(1, notifyCount.get())

            // Notify fires after HANDOFF_DEBOUNCE_MS.
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(2, notifyCount.get())
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)

            monitor.stop()
        }

    @Test
    fun `querySnapshot returns false when default physical network is lost without falling back to system query`() =
        runTest {
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            val wifiNet = ShadowNetwork.newInstance(600)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)

            val queryCallsBeforeLost = bridge.queryCalls.get()
            callback.onLost(wifiNet)

            val snap = monitor.querySnapshot()
            assertFalse(snap.hasPhysicalNetwork)
            assertFalse(snap.hasValidatedInternet)
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertEquals(
                "querySnapshot must not fall back to querySystemConnectivity after active default network is lost",
                queryCallsBeforeLost,
                bridge.queryCalls.get(),
            )

            monitor.stop()
        }

    @Test
    fun `VpnController scheduleInstanceRecoveryLocked waits on hasPhysicalNetwork when physical network drops while VPN stays active`() =
        runTest {
            ShadowVpnService.setPrepareResult(null)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        ),
                )
            val startAttempts = AtomicInteger(0)
            val net =
                SavedNetwork(
                    id = "mesh-offline-recovery",
                    enabled = true,
                    config =
                        NetworkConfig(
                            networkName = "mesh-offline-recovery",
                            networkingMethod = NetworkingMethod.PublicServer,
                        ),
                )
            val settingsFlow = MutableStateFlow(AppSettings(autoStartOnBoot = true))
            val networksFlow = MutableStateFlow(listOf(net))
            val sleepMonitor =
                object : ScreenSleepController {
                    override var isStarted: Boolean = false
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
            val serviceActions =
                object : VpnServiceActions {
                    override fun startVpn(
                        context: Context,
                        spec: TunSpec,
                        activeNetworkNames: List<String>,
                        activeExitNodeLabel: String?,
                        sessionStartWallClockMs: Long?,
                        trafficSummary: String?,
                    ) = Unit

                    override fun stopTun(context: Context) = Unit

                    override fun startForeground(
                        context: Context,
                        text: String,
                        sessionStartWallClockMs: Long?,
                    ) = Unit

                    override fun stopForeground(context: Context) = Unit
                }

            val controller =
                VpnController(
                    context = RuntimeEnvironment.getApplication(),
                    engine = EasyTierEngine(null),
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = testDispatcher,
                    connectivityBridge = bridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                    startEngineInstance = { _, _ ->
                        val attempt = startAttempts.incrementAndGet()
                        if (attempt == 1) {
                            Result.failure(IllegalStateException("initial transient failure"))
                        } else {
                            Result.success(Unit)
                        }
                    },
                    stopEngineInstance = {},
                    stopAllEngineInstances = {},
                    stringProvider = { resId ->
                        when (resId) {
                            R.string.error_no_network -> "error_no_network"
                            R.string.error_no_enabled_networks -> "error_no_enabled_networks"
                            R.string.vpn_state_starting -> "vpn_state_starting"
                            else -> "res_$resId"
                        }
                    },
                )

            try {
                // Start persistent recovery while online: attempt 1 fails and schedules scheduleInstanceRecoveryLocked.
                val recovered = controller.recoverFromSystemRestart(isAlwaysOnVpn = true)
                runCurrent()
                assertTrue(recovered)
                assertEquals(1, startAttempts.get())

                val callback = requireNotNull(bridge.registeredCallback)
                assertNotNull(callback)

                // Establish physical Wi-Fi, then drop it while VPN TUN remains active.
                val wifiNet = ShadowNetwork.newInstance(700)
                callback.onAvailable(wifiNet)
                callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps())
                callback.onLost(wifiNet)
                assertFalse(controller.connectivityMonitor.hasPhysicalNetwork.value)
                assertFalse(controller.connectivityMonitor.querySnapshot().hasPhysicalNetwork)

                // Advance past recovery backoff: recovery must pause waiting on hasPhysicalNetwork (zero restarts).
                advanceTimeBy(60_000L)
                runCurrent()
                assertEquals(1, startAttempts.get())

                // Physical network returns -> recovery immediately resumes and restarts the engine instance.
                val cellNet = ShadowNetwork.newInstance(701)
                callback.onAvailable(cellNet)
                callback.onCapabilitiesChanged(cellNet, physicalCellCaps())
                runCurrent()
                assertEquals(2, startAttempts.get())
            } finally {
                controller.shutdown()
                runCurrent()
            }
        }

    @Test
    fun `interleaving triggerDiscoveryBurst with cancelDiscoveryBurst releases multicast lock without holding lockGuard`() {
        runAcquireRaceScenario(
            expectInvalidationBlocked = false,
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
            expectInvalidationBlocked = false,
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
            expectInvalidationBlocked = true,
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
            screenOffCancel.join(5_000)
            assertFalse("cancelDiscoveryBurst must return immediately without blocking on multicastIpcGuard", screenOffCancel.isAlive)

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
            screenOnTrigger.join(5_000)
            executor.submit {}.get(5, TimeUnit.SECONDS)
            assertFalse(firstTrigger.isAlive)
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
        expectInvalidationBlocked: Boolean,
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
            if (expectInvalidationBlocked) {
                awaitThreadBlocked(invalidationThread)
            } else {
                invalidationThread.join(5_000)
                assertFalse(
                    "Expected ${invalidationThread.name} to return immediately without blocking on multicastIpcGuard",
                    invalidationThread.isAlive,
                )
            }

            allowAcquireToFinish.countDown()
            triggerThread.join(5_000)
            invalidationThread.join(5_000)
            executor.submit {}.get(5, TimeUnit.SECONDS)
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

    @Test
    fun `onLost does not trigger onPhysicalNetworkChanged and cancels pending debounced notification`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            // 1. New physical network followed by onLost before debounce expires: zero callbacks.
            val wifiNet = ShadowNetwork.newInstance(800)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS / 2)
            runCurrent()
            assertEquals(0, notifyCount.get())

            callback.onLost(wifiNet)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(0, notifyCount.get())
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasPhysicalNetwork)
            assertFalse(bridge.lock.isHeld)

            // 2. Settled physical network later lost: zero additional callbacks.
            val cellNet = ShadowNetwork.newInstance(801)
            callback.onAvailable(cellNet)
            callback.onCapabilitiesChanged(cellNet, physicalCellCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())

            callback.onLost(cellNet)
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()

            assertEquals(1, notifyCount.get())
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasPhysicalNetwork)

            monitor.stop()
        }

    @Test
    fun `validation loss suppresses onPhysicalNetworkChanged and cancels pending debounce while recovery notifies`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            // Establish settled validated Wi-Fi network.
            val wifiNet = ShadowNetwork.newInstance(810)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())
            assertTrue(monitor.querySnapshot().hasValidatedInternet)
            val acquiresBeforeLoss = bridge.lock.acquireCalls.get()

            // Validation drops (true -> false): zero callbacks, zero new multicast acquires, snapshot updated.
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = false))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())
            assertEquals(acquiresBeforeLoss, bridge.lock.acquireCalls.get())
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertTrue(monitor.querySnapshot().hasPhysicalNetwork)
            assertFalse(monitor.querySnapshot().hasValidatedInternet)

            // Rapid false -> true -> false flap within HANDOFF_DEBOUNCE_MS cancels pending debounce.
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS / 2)
            runCurrent()
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = false))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())
            assertFalse(monitor.querySnapshot().hasValidatedInternet)

            // Validation recovers (false -> true): triggers one debounced callback.
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(2, notifyCount.get())
            assertTrue(monitor.querySnapshot().hasValidatedInternet)

            monitor.stop()
        }

    @Test
    fun `active network becoming non-physical cancels pending debounce and unvalidated new network still notifies`() =
        runTest {
            val notifyCount = AtomicInteger(0)
            val bridge = RecordingBridge()
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = { notifyCount.incrementAndGet() },
                    bridge = bridge,
                )
            runCurrent()
            monitor.start()
            val callback = requireNotNull(bridge.registeredCallback)

            // Active physical network downgraded to non-physical (!isPhysical) before debounce expires: zero callbacks.
            val wifiNet = ShadowNetwork.newInstance(820)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS / 2)
            runCurrent()
            callback.onCapabilitiesChanged(wifiNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(0, notifyCount.get())
            assertFalse(bridge.lock.isHeld)

            // New physical default network starting unvalidated still notifies (LAN / captive-portal support).
            val lanWifiNet = ShadowNetwork.newInstance(821)
            callback.onAvailable(lanWifiNet)
            callback.onCapabilitiesChanged(lanWifiNet, physicalWifiCaps(validated = false))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(1, notifyCount.get())
            assertTrue(monitor.hasPhysicalNetwork.value)
            assertFalse(monitor.querySnapshot().hasValidatedInternet)

            // Subsequent validation recovery on that network notifies once more.
            callback.onCapabilitiesChanged(lanWifiNet, physicalWifiCaps(validated = true))
            advanceTimeBy(NetworkConnectivityMonitor.HANDOFF_DEBOUNCE_MS + 100L)
            runCurrent()
            assertEquals(2, notifyCount.get())
            assertTrue(monitor.querySnapshot().hasValidatedInternet)

            monitor.stop()
        }

    @Test
    fun `cancelDiscoveryBurst returns immediately and runs MulticastLock release on IO scope`() {
        val callerThread = Thread.currentThread().name
        val releaseThread = AtomicReference<String?>(null)
        val released = CountDownLatch(1)
        val held = AtomicBoolean(false)
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "net-monitor-cancel-io")
            }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val fakeLock =
                object : NetworkConnectivityMonitor.MulticastLockHandle {
                    override val isHeld: Boolean get() = held.get()

                    override fun acquire() {
                        held.set(true)
                    }

                    override fun release() {
                        releaseThread.set(Thread.currentThread().name)
                        held.set(false)
                        released.countDown()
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
                    scope = scope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            executor.submit {}.get(5, TimeUnit.SECONDS)
            monitor.start()
            monitor.putActiveNetworkForTest("wifi-1", isWifi = true, isValidated = true)
            monitor.triggerDiscoveryBurst()
            assertTrue(held.get())

            monitor.cancelDiscoveryBurst()
            assertTrue("Timed out waiting for MulticastLock.release on IO scope", released.await(5, TimeUnit.SECONDS))
            assertFalse(held.get())
            assertTrue(
                "Expected release to run on net-monitor-cancel-io, was ${releaseThread.get()}",
                releaseThread.get()?.startsWith("net-monitor-cancel-io") == true,
            )
            assertNotEquals(callerThread, releaseThread.get())
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun `triggerDiscoveryBurst skips isScreenInteractive on start and cellular and queries once per Wi-Fi burst`() =
        runTest {
            val bridge = RecordingBridge(screenInteractive = true)
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            runCurrent()

            // start() resets activeDefaultNetwork to null -> zero isScreenInteractive() calls.
            monitor.start()
            assertEquals(0, bridge.screenInteractiveCalls.get())
            assertEquals(0, bridge.lock.acquireCalls.get())

            val callback = requireNotNull(bridge.registeredCallback)

            // Cellular default network and explicit triggerDiscoveryBurst() -> zero isScreenInteractive() calls.
            val cellNet = ShadowNetwork.newInstance(950)
            callback.onAvailable(cellNet)
            callback.onCapabilitiesChanged(cellNet, physicalCellCaps(validated = true))
            monitor.triggerDiscoveryBurst()
            runCurrent()
            assertEquals(0, bridge.screenInteractiveCalls.get())
            assertEquals(0, bridge.lock.acquireCalls.get())

            // Wi-Fi default network triggers one discovery burst -> exactly one isScreenInteractive() call.
            val wifiNet = ShadowNetwork.newInstance(951)
            callback.onAvailable(wifiNet)
            callback.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            runCurrent()
            assertEquals(1, bridge.screenInteractiveCalls.get())
            assertEquals(1, bridge.lock.acquireCalls.get())
            assertTrue(bridge.lock.isHeld)

            // Explicit Wi-Fi burst while screen interactive -> exactly one additional isScreenInteractive() call.
            monitor.triggerDiscoveryBurst()
            assertEquals(2, bridge.screenInteractiveCalls.get())
            assertTrue(bridge.lock.isHeld)

            // Cancelling burst and expiring/stopping -> zero additional isScreenInteractive() calls.
            monitor.cancelDiscoveryBurst()
            runCurrent()
            assertEquals(2, bridge.screenInteractiveCalls.get())
            assertFalse(bridge.lock.isHeld)

            // Wi-Fi burst while screen is off -> one isScreenInteractive() call, zero lock acquisitions.
            bridge.screenInteractive = false
            monitor.triggerDiscoveryBurst()
            assertEquals(3, bridge.screenInteractiveCalls.get())
            assertEquals(1, bridge.lock.acquireCalls.get())
            assertFalse(bridge.lock.isHeld)

            monitor.stop()
            assertEquals(3, bridge.screenInteractiveCalls.get())
        }

    @Test
    fun `stop skips querySystemConnectivity when live default or VPN fallback state was observed`() =
        runTest {
            val bridge =
                RecordingBridge(
                    systemSnapshot =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        ),
                )
            val monitor =
                NetworkConnectivityMonitor(
                    scope = backgroundScope,
                    onPhysicalNetworkChanged = {},
                    bridge = bridge,
                )
            runCurrent()

            // Case 1: Physical default network observed -> stop() must skip querySystemConnectivity().
            monitor.start()
            val callback1 = requireNotNull(bridge.registeredCallback)
            val wifiNet = ShadowNetwork.newInstance(960)
            callback1.onAvailable(wifiNet)
            callback1.onCapabilitiesChanged(wifiNet, physicalWifiCaps(validated = true))
            callback1.onLost(wifiNet)
            assertFalse(monitor.hasPhysicalNetwork.value)

            val queriesBeforeDefaultStop = bridge.queryCalls.get()
            monitor.stop()
            assertEquals(queriesBeforeDefaultStop, bridge.queryCalls.get())
            assertFalse(monitor.hasPhysicalNetwork.value)

            // Case 2: VPN fallback callback/seed observed -> stop() must skip querySystemConnectivity().
            monitor.start()
            val callback2 = requireNotNull(bridge.registeredCallback)
            val vpnNet = ShadowNetwork.newInstance(961)
            callback2.onCapabilitiesChanged(vpnNet, vpnCaps(includeNotVpn = false, includeTransportVpn = true))
            runCurrent()
            val fallbackCallback = requireNotNull(bridge.physicalFallbackCallback)
            val physNet = ShadowNetwork.newInstance(962)
            fallbackCallback.onCapabilitiesChanged(physNet, physicalWifiCaps(validated = true))
            assertTrue(monitor.hasPhysicalNetwork.value)

            val queriesBeforeFallbackStop = bridge.queryCalls.get()
            monitor.stop()
            assertEquals(queriesBeforeFallbackStop, bridge.queryCalls.get())
            assertTrue(monitor.hasPhysicalNetwork.value)

            // Case 3: stop() before any live callback fires -> must querySystemConnectivity() to refresh state.
            bridge.systemSnapshot =
                NetworkConnectivityMonitor.ConnectivitySnapshot(
                    hasPhysicalNetwork = false,
                    hasValidatedInternet = false,
                )
            monitor.start()
            val queriesBeforeUnobservedStop = bridge.queryCalls.get()
            monitor.stop()
            assertEquals(queriesBeforeUnobservedStop + 1, bridge.queryCalls.get())
            assertFalse(monitor.hasPhysicalNetwork.value)
        }
}
