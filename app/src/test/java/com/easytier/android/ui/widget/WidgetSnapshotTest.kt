package com.easytier.android.ui.widget

import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.SavedNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSnapshotTest {
    private fun network(
        id: String,
        name: String,
        enabled: Boolean = true,
    ): SavedNetwork =
        SavedNetwork(
            id = id,
            enabled = enabled,
            config = NetworkConfig(instanceId = id, networkName = name),
        )

    private fun runningInfo(ip: Long): NetworkInstanceRunningInfo =
        NetworkInstanceRunningInfo(
            running = true,
            myNodeInfo =
                MyNodeInfo(
                    virtualIpv4 = Ipv4Inet(address = Ipv4Addr(addr = ip), networkLength = 24),
                ),
        )

    @Test
    fun stoppedWithNoEnabledNetworksMapsToNoNetwork() {
        val snapshot =
            resolveWidgetSnapshot(
                runtime = WidgetRuntimeSnapshot(lifecycleState = ServiceLifecycleState.Stopped),
                savedNetworks = listOf(network("n1", "Home Mesh", enabled = false)),
            )

        assertFalse(snapshot.serviceActive)
        assertEquals(WidgetStatus.NO_NETWORK, snapshot.status)
        assertEquals(0, snapshot.activeNetworkCount)
        assertEquals(1, snapshot.totalNetworkCount)
        assertEquals(WidgetNetworkStatus.OFF, snapshot.networks.single().status)
        assertNull(snapshot.networks.single().virtualIp)
    }

    @Test
    fun stoppedWithEnabledNetworksMapsToOffAndPreservesEnabledFlags() {
        val snapshot =
            resolveWidgetSnapshot(
                runtime = WidgetRuntimeSnapshot(lifecycleState = ServiceLifecycleState.Stopped),
                savedNetworks =
                    listOf(
                        network("n1", "Home Mesh", enabled = true),
                        network("n2", "Backup NAS", enabled = false),
                    ),
            )

        assertFalse(snapshot.serviceActive)
        assertEquals(WidgetStatus.OFF, snapshot.status)
        assertEquals(0, snapshot.activeNetworkCount)
        assertEquals(2, snapshot.totalNetworkCount)
        assertTrue(snapshot.networks[0].enabled)
        assertEquals(WidgetNetworkStatus.OFF, snapshot.networks[0].status)
        assertFalse(snapshot.networks[1].enabled)
        assertEquals(WidgetNetworkStatus.OFF, snapshot.networks[1].status)
    }

    @Test
    fun runningServiceMapsVirtualIpsAndActiveCounts() {
        // 10.144.0.1 = (10 << 24) | (144 << 16) | 1
        val ip1 = (10L shl 24) or (144L shl 16) or 1L
        val ip2 = (10L shl 24) or (144L shl 16) or (1L shl 8) or 5L
        val snapshot =
            resolveWidgetSnapshot(
                runtime =
                    WidgetRuntimeSnapshot(
                        lifecycleState = ServiceLifecycleState.Running,
                        instanceStates =
                            mapOf(
                                "n1" to InstanceState.Running(runningInfo(ip1)),
                                "n2" to InstanceState.Running(runningInfo(ip2)),
                            ),
                    ),
                savedNetworks =
                    listOf(
                        network("n1", "Home Mesh", enabled = true),
                        network("n2", "Office Lab", enabled = true),
                        network("n3", "Backup NAS", enabled = false),
                    ),
            )

        assertTrue(snapshot.serviceActive)
        assertEquals(WidgetStatus.RUNNING, snapshot.status)
        assertEquals(2, snapshot.activeNetworkCount)
        assertEquals(3, snapshot.totalNetworkCount)
        assertEquals(WidgetNetworkStatus.RUNNING, snapshot.networks[0].status)
        assertEquals("10.144.0.1", snapshot.networks[0].virtualIp)
        assertEquals(WidgetNetworkStatus.RUNNING, snapshot.networks[1].status)
        assertEquals("10.144.1.5", snapshot.networks[1].virtualIp)
        assertEquals(WidgetNetworkStatus.OFF, snapshot.networks[2].status)
        assertNull(snapshot.networks[2].virtualIp)
    }

    @Test
    fun sleepingStartingOfflineAndErrorStatesMapCorrectly() {
        val sleeping =
            resolveWidgetSnapshot(
                runtime =
                    WidgetRuntimeSnapshot(
                        lifecycleState = ServiceLifecycleState.Running,
                        isSleeping = true,
                    ),
                savedNetworks = listOf(network("n1", "Home Mesh", enabled = true)),
            )
        assertTrue(sleeping.serviceActive)
        assertEquals(WidgetStatus.SLEEPING, sleeping.status)
        assertEquals(WidgetNetworkStatus.SLEEPING, sleeping.networks.single().status)

        val starting =
            resolveWidgetSnapshot(
                runtime =
                    WidgetRuntimeSnapshot(
                        lifecycleState = ServiceLifecycleState.Starting,
                        instanceStates = mapOf("n1" to InstanceState.Starting),
                    ),
                savedNetworks = listOf(network("n1", "Home Mesh", enabled = true)),
            )
        assertEquals(WidgetStatus.STARTING, starting.status)
        assertEquals(WidgetNetworkStatus.STARTING, starting.networks.single().status)
        assertEquals(1, starting.activeNetworkCount)

        val offlineWithError =
            resolveWidgetSnapshot(
                runtime =
                    WidgetRuntimeSnapshot(
                        lifecycleState = ServiceLifecycleState.Offline,
                        instanceStates = mapOf("n1" to InstanceState.Error("boom")),
                    ),
                savedNetworks = listOf(network("n1", " ", enabled = true)),
            )
        assertEquals(WidgetStatus.OFFLINE, offlineWithError.status)
        assertEquals(WidgetNetworkStatus.ERROR, offlineWithError.networks.single().status)
        assertEquals("n1", offlineWithError.networks.single().name)
    }
}
