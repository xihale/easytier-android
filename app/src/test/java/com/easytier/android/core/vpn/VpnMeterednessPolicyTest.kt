package com.easytier.android.core.vpn

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.easytier.android.core.vpn.EasyTierVpnService.Companion.AppliedUnderlyingState
import com.easytier.android.core.vpn.EasyTierVpnService.Companion.PhysicalNetworkCapabilities
import com.easytier.android.core.vpn.EasyTierVpnService.Companion.UnderlyingNetworkAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowVpnService
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    shadows = [
        VpnMeterednessPolicyTest.RecordingVpnServiceShadow::class,
        VpnMeterednessPolicyTest.ControllableConnectivityManagerShadow::class,
    ],
)
class VpnMeterednessPolicyTest {
    @Implements(VpnService::class)
    class RecordingVpnServiceShadow : ShadowVpnService() {
        val calls = mutableListOf<List<Network>?>()
        var handler: (Array<Network>?) -> Boolean = { true }

        @Implementation
        fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
            calls += networks?.toList()
            return handler(networks)
        }
    }

    @Implements(ConnectivityManager::class)
    class ControllableConnectivityManagerShadow : ShadowConnectivityManager() {
        var activeNetworkOverride: Network? = null
        var useActiveNetworkOverride: Boolean = false
        var activeNetworkQueryCount: Int = 0
            private set
        var networkCapabilitiesQueryCount: Int = 0
            private set
        val unregisteredCallbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
        var onUnregisterNetworkCallback: ((ConnectivityManager.NetworkCallback) -> Unit)? = null

        fun resetQueryCounts() {
            activeNetworkQueryCount = 0
            networkCapabilitiesQueryCount = 0
        }

        @Implementation
        override fun getActiveNetwork(): Network? {
            activeNetworkQueryCount++
            return if (useActiveNetworkOverride) {
                activeNetworkOverride
            } else {
                super.getActiveNetwork()
            }
        }

        @Implementation
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities? {
            networkCapabilitiesQueryCount++
            return super.getNetworkCapabilities(network)
        }

        @Implementation
        override fun unregisterNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback) {
            unregisteredCallbacks += networkCallback
            onUnregisterNetworkCallback?.invoke(networkCallback)
            super.unregisterNetworkCallback(networkCallback)
        }
    }

    private class QueuedExecutor : Executor {
        private val pending = ArrayDeque<Runnable>()

        val pendingCount: Int
            get() = pending.size

        override fun execute(command: Runnable) {
            pending.addLast(command)
        }

        fun drainAll() {
            while (pending.isNotEmpty()) {
                pending.removeFirst().run()
            }
        }
    }

    private class TrackingParcelFileDescriptor(
        wrapped: ParcelFileDescriptor,
        private val onClose: () -> Unit = {},
    ) : ParcelFileDescriptor(wrapped) {
        var closeCount: Int = 0
            private set

        override fun close() {
            closeCount++
            onClose()
            super.close()
        }
    }

    private fun createServiceHarness(): ServiceHarness {
        val controller = Robolectric.buildService(EasyTierVpnService::class.java).create()
        val service = controller.get()
        val teardownExecutor = QueuedExecutor()
        service.teardownExecutor = teardownExecutor
        val vpnShadow = Shadow.extract<RecordingVpnServiceShadow>(service)
        val cm = service.getSystemService(ConnectivityManager::class.java)
        val cmShadow = Shadow.extract<ControllableConnectivityManagerShadow>(cm)
        cmShadow.useActiveNetworkOverride = true
        return ServiceHarness(controller, service, vpnShadow, cmShadow, teardownExecutor)
    }

    private class ServiceHarness(
        val controller: ServiceController<EasyTierVpnService>,
        val service: EasyTierVpnService,
        val vpnShadow: RecordingVpnServiceShadow,
        val cmShadow: ControllableConnectivityManagerShadow,
        val teardownExecutor: QueuedExecutor,
    ) {
        private val tempFiles = mutableListOf<File>()

        fun activateTun(): ConnectivityManager.NetworkCallback = activateTunWithTracking().first

        fun activateTunWithTracking(onClose: () -> Unit = {}): Pair<ConnectivityManager.NetworkCallback, TrackingParcelFileDescriptor> {
            ReflectionHelpers.setField(service, "stopped", false)
            val tmp = File.createTempFile("easytier-tun-test", ".tmp").also { tempFiles += it }
            val pfd =
                TrackingParcelFileDescriptor(
                    wrapped = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY),
                    onClose = onClose,
                )
            ReflectionHelpers.setField(service, "vpnInterface", pfd)
            assertTrue(service.registerDefaultNetworkCallbackIfNeeded())
            val callback =
                ReflectionHelpers.getField<ConnectivityManager.NetworkCallback>(
                    service,
                    "defaultNetworkCallback",
                )
            assertNotNull(callback)
            return callback to pfd
        }

        fun close() {
            service.stopVpn()
            teardownExecutor.drainAll()
            tempFiles.forEach { it.delete() }
        }
    }

    private fun createPhysicalNetwork(
        netId: Int,
        unmetered: Boolean,
        cmShadow: ControllableConnectivityManagerShadow,
    ): Pair<Network, NetworkCapabilities> {
        val network = ShadowNetwork.newInstance(netId)
        val caps =
            ShadowNetworkCapabilities.newInstance().apply {
                val shadow = Shadows.shadowOf(this)
                shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                if (unmetered) {
                    shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }
        cmShadow.setNetworkCapabilities(network, caps)
        return network to caps
    }

    @Test
    fun `unmetered wifi binds underlying network and keeps builder unmetered`() {
        val wifiCaps = PhysicalNetworkCapabilities(hasNotVpn = true, hasNotMetered = true)

        assertTrue(EasyTierVpnService.isPhysicalNetwork(wifiCaps))
        assertEquals(
            UnderlyingNetworkAction.SET_NETWORK,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(wifiCaps),
        )
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = true,
                activeCapabilities = wifiCaps,
            ),
        )
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = wifiCaps,
                fallbackActiveNetworkMetered = true,
            ),
        )
    }

    @Test
    fun `metered cellular binds underlying network when callback active and marks metered on fallback`() {
        val cellularCaps = PhysicalNetworkCapabilities(hasNotVpn = true, hasNotMetered = false)

        assertTrue(EasyTierVpnService.isPhysicalNetwork(cellularCaps))
        assertEquals(
            UnderlyingNetworkAction.SET_NETWORK,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(cellularCaps),
        )
        // With callback active, builder uses setMetered(false) so Android derives meteredness
        // dynamically from setUnderlyingNetworks(arrayOf(cellularNetwork)).
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = true,
                activeCapabilities = cellularCaps,
            ),
        )
        // Without callback, static builder flag reflects metered cellular capability.
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = cellularCaps,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }

    @Test
    fun `vpn network is filtered out and defaults to metered on fallback`() {
        val vpnCaps = PhysicalNetworkCapabilities(hasNotVpn = false, hasNotMetered = true)

        assertFalse(EasyTierVpnService.isPhysicalNetwork(vpnCaps))
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(vpnCaps),
        )
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = vpnCaps,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }

    @Test
    fun `offline loss clears underlying networks for active or unknown network and ignores stale loss`() {
        val wifiToken = Any()
        val cellularToken = Any()

        assertNull(EasyTierVpnService.inspectNetworkCapabilities(null))
        assertFalse(EasyTierVpnService.isPhysicalNetwork(null))
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(null),
        )

        assertEquals(
            UnderlyingNetworkAction.SET_EMPTY,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = wifiToken,
                lostNetwork = wifiToken,
            ),
        )
        assertEquals(
            UnderlyingNetworkAction.SET_EMPTY,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = null,
                lostNetwork = wifiToken,
            ),
        )
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = cellularToken,
                lostNetwork = wifiToken,
            ),
        )
    }

    @Test
    fun `callback registration failure falls back to active network meteredness or defaults to metered`() {
        // ConnectivityManager unavailable (no capabilities and no fallback value) -> default metered
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = null,
            ),
        )

        // Capabilities unavailable, ConnectivityManager.isActiveNetworkMetered == true -> metered
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = true,
            ),
        )

        // Capabilities unavailable, ConnectivityManager.isActiveNetworkMetered == false -> unmetered
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }

    @Test
    fun `shouldApplyUnderlyingNetwork compares tri-state applied state against target network`() {
        val wifiToken = Any()
        val cellularToken = Any()

        assertTrue(EasyTierVpnService.shouldApplyUnderlyingNetwork(AppliedUnderlyingState.Unset, wifiToken))
        assertTrue(EasyTierVpnService.shouldApplyUnderlyingNetwork(AppliedUnderlyingState.Unset, null))
        assertFalse(EasyTierVpnService.shouldApplyUnderlyingNetwork(AppliedUnderlyingState.Empty, null))
        assertTrue(EasyTierVpnService.shouldApplyUnderlyingNetwork(AppliedUnderlyingState.Empty, wifiToken))
        assertFalse(
            EasyTierVpnService.shouldApplyUnderlyingNetwork(
                AppliedUnderlyingState.Single(wifiToken),
                wifiToken,
            ),
        )
        assertTrue(
            EasyTierVpnService.shouldApplyUnderlyingNetwork(
                AppliedUnderlyingState.Single(wifiToken),
                cellularToken,
            ),
        )
        assertTrue(
            EasyTierVpnService.shouldApplyUnderlyingNetwork(
                AppliedUnderlyingState.Single(wifiToken),
                null,
            ),
        )
    }

    @Test
    fun `100 repeated onCapabilitiesChanged ticks on one network trigger only 1 IPC call`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(101, unmetered = true, harness.cmShadow)

            repeat(100) {
                callback.onCapabilitiesChanged(wifi, wifiCaps)
            }

            assertEquals(1, harness.vpnShadow.calls.size)
            assertEquals(listOf(wifi), harness.vpnShadow.calls.single())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `wifi to cellular handoff applies each network once and ignores stale wifi loss`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(201, unmetered = true, harness.cmShadow)
            val (cellular, cellularCaps) = createPhysicalNetwork(202, unmetered = false, harness.cmShadow)
            harness.cmShadow.resetQueryCounts()

            callback.onAvailable(wifi)
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            callback.onAvailable(cellular)
            callback.onCapabilitiesChanged(cellular, cellularCaps)
            callback.onLost(wifi)

            assertEquals(listOf(listOf(wifi), listOf(cellular)), harness.vpnShadow.calls)
            assertEquals(0, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(0, harness.cmShadow.networkCapabilitiesQueryCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `repeated onLost events apply empty array once on cold offline start and after disconnect`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(301, unmetered = true, harness.cmShadow)

            // Cold start while offline: Unset -> Empty applies once; subsequent onLost skips IPC.
            callback.onLost(wifi)
            callback.onLost(wifi)
            assertEquals(listOf(emptyList<Network>()), harness.vpnShadow.calls)

            // Reconnect to Wi-Fi, then lose Wi-Fi twice: transitions Empty -> Single -> Empty once.
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            callback.onLost(wifi)
            callback.onLost(wifi)
            assertEquals(
                listOf(emptyList(), listOf(wifi), emptyList()),
                harness.vpnShadow.calls,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun `syncUnderlyingNetworks skips duplicate IPC when callback already applied same network`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(401, unmetered = true, harness.cmShadow)
            harness.cmShadow.activeNetworkOverride = wifi

            // Callback applies first, then sync sees same active physical network -> skipped without CM queries.
            callback.onAvailable(wifi)
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            harness.cmShadow.resetQueryCounts()
            harness.service.syncUnderlyingNetworks()
            assertEquals(listOf(listOf(wifi)), harness.vpnShadow.calls)
            assertEquals(0, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(0, harness.cmShadow.networkCapabilitiesQueryCount)

            // Reset session: sync applies first on cold start, then callback sees same network -> skipped.
            harness.service.stopVpn()
            val newCallback = harness.activateTun()
            harness.cmShadow.resetQueryCounts()
            harness.service.syncUnderlyingNetworks()
            assertEquals(1, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(1, harness.cmShadow.networkCapabilitiesQueryCount)
            newCallback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(listOf(listOf(wifi), listOf(wifi)), harness.vpnShadow.calls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `failed or throwing setUnderlyingNetworks keeps prior state and retries on next event`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(501, unmetered = true, harness.cmShadow)
            harness.cmShadow.activeNetworkOverride = wifi

            // Return false -> state stays Unset, next capability tick retries.
            harness.vpnShadow.handler = { false }
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(1, harness.vpnShadow.calls.size)

            // Throw exception -> state still Unset, sync retries.
            harness.vpnShadow.handler = { throw SecurityException("binder failure") }
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(2, harness.vpnShadow.calls.size)

            // Succeed -> state commits to Single(wifi), subsequent tick is deduplicated.
            harness.vpnShadow.handler = { true }
            harness.service.syncUnderlyingNetworks()
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(3, harness.vpnShadow.calls.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `in-flight network switch releases lock and does not commit stale applied state`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(601, unmetered = true, harness.cmShadow)
            val (cellular, cellularCaps) = createPhysicalNetwork(602, unmetered = false, harness.cmShadow)

            var injectedHandoff = false
            harness.vpnShadow.handler = { networks ->
                if (!injectedHandoff && networks?.singleOrNull() == wifi) {
                    injectedHandoff = true
                    // Simulate cellular arriving while Wi-Fi Binder IPC is still in flight.
                    callback.onCapabilitiesChanged(cellular, cellularCaps)
                }
                true
            }

            callback.onCapabilitiesChanged(wifi, wifiCaps)

            // Cellular was applied during Wi-Fi IPC and committed; stale Wi-Fi return must not overwrite it.
            assertEquals(listOf(listOf(wifi), listOf(cellular)), harness.vpnShadow.calls)
            // Repeated cellular tick is deduplicated because Single(cellular) is committed.
            callback.onCapabilitiesChanged(cellular, cellularCaps)
            assertEquals(2, harness.vpnShadow.calls.size)
            // Switching back to Wi-Fi must still apply because applied state is Single(cellular), not Single(wifi).
            callback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(
                listOf(listOf(wifi), listOf(cellular), listOf(wifi)),
                harness.vpnShadow.calls,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun `stopVpn resets applied state so next VPN session re-applies same physical network`() {
        val harness = createServiceHarness()
        try {
            val firstCallback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(701, unmetered = true, harness.cmShadow)

            firstCallback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(1, harness.vpnShadow.calls.size)

            harness.service.stopVpn()
            val secondCallback = harness.activateTun()
            secondCallback.onCapabilitiesChanged(wifi, wifiCaps)
            secondCallback.onCapabilitiesChanged(wifi, wifiCaps)

            assertEquals(listOf(listOf(wifi), listOf(wifi)), harness.vpnShadow.calls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `onAvailable does not query ConnectivityManager synchronously`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, _) = createPhysicalNetwork(801, unmetered = true, harness.cmShadow)
            harness.cmShadow.resetQueryCounts()

            callback.onAvailable(wifi)

            assertEquals(0, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(0, harness.cmShadow.networkCapabilitiesQueryCount)
            assertTrue(harness.vpnShadow.calls.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `resolveMeteredForBuilder skips ConnectivityManager IPC when callback is active`() {
        val harness = createServiceHarness()
        try {
            val (wifi, _) = createPhysicalNetwork(901, unmetered = true, harness.cmShadow)
            val (cellular, _) = createPhysicalNetwork(902, unmetered = false, harness.cmShadow)
            harness.cmShadow.activeNetworkOverride = cellular
            harness.cmShadow.resetQueryCounts()

            assertFalse(harness.service.resolveMeteredForBuilder(defaultNetworkCallbackActive = true))
            assertEquals(0, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(0, harness.cmShadow.networkCapabilitiesQueryCount)

            assertTrue(harness.service.resolveMeteredForBuilder(defaultNetworkCallbackActive = false))
            assertEquals(1, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(1, harness.cmShadow.networkCapabilitiesQueryCount)

            harness.cmShadow.activeNetworkOverride = wifi
            harness.cmShadow.resetQueryCounts()
            assertFalse(harness.service.resolveMeteredForBuilder(defaultNetworkCallbackActive = false))
            assertEquals(1, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(1, harness.cmShadow.networkCapabilitiesQueryCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `syncUnderlyingNetworks queries ConnectivityManager when callback is inactive`() {
        val harness = createServiceHarness()
        try {
            val callback = harness.activateTun()
            val (wifi, wifiCaps) = createPhysicalNetwork(1001, unmetered = true, harness.cmShadow)
            val (cellular, _) = createPhysicalNetwork(1002, unmetered = false, harness.cmShadow)
            harness.cmShadow.activeNetworkOverride = cellular

            callback.onCapabilitiesChanged(wifi, wifiCaps)
            // Simulate callback becoming inactive while appliedUnderlyingState is Single(wifi).
            ReflectionHelpers.setField(harness.service, "defaultNetworkCallback", null)
            harness.cmShadow.resetQueryCounts()

            harness.service.syncUnderlyingNetworks()

            assertEquals(1, harness.cmShadow.activeNetworkQueryCount)
            assertEquals(1, harness.cmShadow.networkCapabilitiesQueryCount)
            assertEquals(listOf(listOf(wifi), listOf(cellular)), harness.vpnShadow.calls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `stopVpn offloads unregisterNetworkCallback before close without main-thread blocking`() {
        val harness = createServiceHarness()
        try {
            val events = mutableListOf<String>()
            harness.cmShadow.onUnregisterNetworkCallback = { events += "unregister" }
            val (callback, pfd) = harness.activateTunWithTracking(onClose = { events += "close" })

            harness.service.stopVpn()

            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "stopped"))
            assertNull(ReflectionHelpers.getField<ParcelFileDescriptor?>(harness.service, "vpnInterface"))
            assertNull(
                ReflectionHelpers.getField<ConnectivityManager.NetworkCallback?>(
                    harness.service,
                    "defaultNetworkCallback",
                ),
            )
            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(0, pfd.closeCount)
            assertTrue(events.isEmpty())
            assertEquals(1, harness.teardownExecutor.pendingCount)

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(callback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(1, pfd.closeCount)
            assertEquals(listOf("unregister", "close"), events)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `unregisterDefaultNetworkCallback offloads unregisterNetworkCallback off calling thread`() {
        val harness = createServiceHarness()
        try {
            val (callback, pfd) = harness.activateTunWithTracking()

            harness.service.unregisterDefaultNetworkCallback()

            assertNull(
                ReflectionHelpers.getField<ConnectivityManager.NetworkCallback?>(
                    harness.service,
                    "defaultNetworkCallback",
                ),
            )
            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(0, pfd.closeCount)
            assertEquals(1, harness.teardownExecutor.pendingCount)

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(callback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(0, pfd.closeCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `onStartCommand ACTION_STOP offloads teardown IPC and close off main thread`() {
        val harness = createServiceHarness()
        try {
            val events = mutableListOf<String>()
            harness.cmShadow.onUnregisterNetworkCallback = { events += "unregister" }
            val (callback, pfd) = harness.activateTunWithTracking(onClose = { events += "close" })

            val stopIntent = Intent(harness.service, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_STOP)
            harness.service.onStartCommand(stopIntent, 0, 1)

            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(0, pfd.closeCount)
            assertTrue(events.isEmpty())
            assertEquals(1, harness.teardownExecutor.pendingCount)

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(callback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(1, pfd.closeCount)
            assertEquals(listOf("unregister", "close"), events)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `onRevoke offloads teardown IPC and close off main thread`() {
        val harness = createServiceHarness()
        try {
            val events = mutableListOf<String>()
            harness.cmShadow.onUnregisterNetworkCallback = { events += "unregister" }
            val (callback, pfd) = harness.activateTunWithTracking(onClose = { events += "close" })

            harness.service.onRevoke()

            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(0, pfd.closeCount)
            assertTrue(events.isEmpty())
            assertEquals(1, harness.teardownExecutor.pendingCount)

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(callback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(1, pfd.closeCount)
            assertEquals(listOf("unregister", "close"), events)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `onDestroy offloads teardown and completes unregister before close after scope cancellation`() {
        val harness = createServiceHarness()
        try {
            val events = mutableListOf<String>()
            harness.cmShadow.onUnregisterNetworkCallback = { events += "unregister" }
            val (callback, pfd) = harness.activateTunWithTracking(onClose = { events += "close" })

            harness.controller.destroy()

            val scope = ReflectionHelpers.getField<CoroutineScope>(harness.service, "scope")
            assertFalse(scope.isActive)
            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(0, pfd.closeCount)
            assertTrue(events.isEmpty())
            assertEquals(1, harness.teardownExecutor.pendingCount)

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(callback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(1, pfd.closeCount)
            assertEquals(listOf("unregister", "close"), events)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `rapid stop then start resets state synchronously and queued cleanup only closes old session`() {
        val harness = createServiceHarness()
        try {
            val (wifi, wifiCaps) = createPhysicalNetwork(1101, unmetered = true, harness.cmShadow)
            val (firstCallback, firstPfd) = harness.activateTunWithTracking()
            firstCallback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(listOf(listOf(wifi)), harness.vpnShadow.calls)

            harness.service.stopVpn()
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "stopped"))
            assertEquals(0, firstPfd.closeCount)
            assertTrue(harness.cmShadow.unregisteredCallbacks.isEmpty())
            assertEquals(1, harness.teardownExecutor.pendingCount)

            val (secondCallback, secondPfd) = harness.activateTunWithTracking()
            assertSame(secondCallback, ReflectionHelpers.getField(harness.service, "defaultNetworkCallback"))
            assertSame(secondPfd, ReflectionHelpers.getField(harness.service, "vpnInterface"))

            harness.teardownExecutor.drainAll()

            assertEquals(listOf(firstCallback), harness.cmShadow.unregisteredCallbacks)
            assertEquals(1, firstPfd.closeCount)
            assertEquals(0, secondPfd.closeCount)
            assertSame(secondCallback, ReflectionHelpers.getField(harness.service, "defaultNetworkCallback"))
            assertSame(secondPfd, ReflectionHelpers.getField(harness.service, "vpnInterface"))

            secondCallback.onCapabilitiesChanged(wifi, wifiCaps)
            assertEquals(listOf(listOf(wifi), listOf(wifi)), harness.vpnShadow.calls)
        } finally {
            harness.close()
        }
    }
}
