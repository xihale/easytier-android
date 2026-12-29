package com.easytier.android.ui.screens.networks

import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.ui.screens.status.ExitNodeEffectiveStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworksUiStateTest {
    private fun network(
        id: String,
        name: String,
        enabled: Boolean = true,
        method: NetworkingMethod = NetworkingMethod.PublicServer,
    ) = SavedNetwork(
        id = id,
        config =
            NetworkConfig(
                networkName = name,
                networkingMethod = method,
            ),
        enabled = enabled,
    )

    private fun ipv4(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): Ipv4Inet =
        Ipv4Inet(
            address =
                Ipv4Addr(
                    ((a.toLong() and 0xFF) shl 24) or
                        ((b.toLong() and 0xFF) shl 16) or
                        ((c.toLong() and 0xFF) shl 8) or
                        (d.toLong() and 0xFF),
                ),
            networkLength = 24,
        )

    @Test
    fun `projectNetworkRowStatus is invariant across peer byte and latency ticks`() {
        val ip = ipv4(10, 144, 144, 2)
        val tick1 =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes = listOf(Route(peerId = 10, pathLatency = 15)),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 10,
                                conns =
                                    listOf(
                                        PeerConnInfo(
                                            stats =
                                                PeerConnStats(
                                                    rxBytes = "1024",
                                                    txBytes = "2048",
                                                    latencyUs = "15000",
                                                ),
                                            lossRate = 0.0f,
                                        ),
                                    ),
                            ),
                        ),
                ),
            )
        val tick2 =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes = listOf(Route(peerId = 10, pathLatency = 82)),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 10,
                                conns =
                                    listOf(
                                        PeerConnInfo(
                                            stats =
                                                PeerConnStats(
                                                    rxBytes = "987654321",
                                                    txBytes = "123456789",
                                                    latencyUs = "82000",
                                                ),
                                            lossRate = 0.08f,
                                        ),
                                    ),
                            ),
                        ),
                ),
            )

        val status1 = projectNetworkRowStatus(tick1, NetworkingMethod.PublicServer)
        val status2 = projectNetworkRowStatus(tick2, NetworkingMethod.PublicServer)

        assertEquals(NetworkRowStatus.Running("10.144.144.2"), status1)
        assertEquals(status1, status2)
    }

    @Test
    fun `projectNetworkRowStatus covers all status transitions`() {
        assertEquals(
            NetworkRowStatus.Stopped,
            projectNetworkRowStatus(null, NetworkingMethod.PublicServer),
        )
        assertEquals(
            NetworkRowStatus.Stopped,
            projectNetworkRowStatus(InstanceState.Stopped, NetworkingMethod.PublicServer),
        )
        assertEquals(
            NetworkRowStatus.Starting,
            projectNetworkRowStatus(InstanceState.Starting, NetworkingMethod.PublicServer),
        )
        assertEquals(
            NetworkRowStatus.Connecting,
            projectNetworkRowStatus(
                InstanceState.Running(NetworkInstanceRunningInfo(running = true)),
                NetworkingMethod.PublicServer,
            ),
        )
        assertEquals(
            NetworkRowStatus.Connecting,
            projectNetworkRowStatus(
                InstanceState.Running(NetworkInstanceRunningInfo(running = true)),
                NetworkingMethod.Manual,
            ),
        )
        assertEquals(
            NetworkRowStatus.Running("10.126.126.1"),
            projectNetworkRowStatus(
                InstanceState.Running(
                    NetworkInstanceRunningInfo(
                        running = true,
                        myNodeInfo = MyNodeInfo(virtualIpv4 = ipv4(10, 126, 126, 1)),
                    ),
                ),
                NetworkingMethod.PublicServer,
            ),
        )
        assertEquals(
            NetworkRowStatus.Running(null),
            projectNetworkRowStatus(
                InstanceState.Running(
                    NetworkInstanceRunningInfo(
                        running = true,
                        peers = listOf(PeerInfo(peerId = 42)),
                    ),
                ),
                NetworkingMethod.PublicServer,
            ),
        )
        assertEquals(
            NetworkRowStatus.Running(null),
            projectNetworkRowStatus(
                InstanceState.Running(
                    NetworkInstanceRunningInfo(
                        running = true,
                        routes = listOf(Route(peerId = 42)),
                    ),
                ),
                NetworkingMethod.Manual,
            ),
        )
        assertEquals(
            NetworkRowStatus.Error("bind failed"),
            projectNetworkRowStatus(
                InstanceState.Error("bind failed"),
                NetworkingMethod.PublicServer,
            ),
        )
    }

    @Test
    fun `projectNetworkRowStatus keeps Standalone running without peers out of Connecting`() {
        val emptyRunning = InstanceState.Running(NetworkInstanceRunningInfo(running = true))

        assertEquals(
            NetworkRowStatus.Running(null),
            projectNetworkRowStatus(emptyRunning, NetworkingMethod.Standalone),
        )
    }

    @Test
    fun `projectNetworkRowStatuses keys by network id and stays equal across traffic ticks`() {
        val publicNet = network("id-1", "shared", method = NetworkingMethod.PublicServer)
        val standaloneNet = network("id-2", "shared", method = NetworkingMethod.Standalone)
        val emptyRunning = InstanceState.Running(NetworkInstanceRunningInfo(running = true))

        val statuses =
            projectNetworkRowStatuses(
                networks = listOf(publicNet, standaloneNet),
                states =
                    mapOf(
                        "id-1" to emptyRunning,
                        "id-2" to emptyRunning,
                    ),
            )

        assertEquals(NetworkRowStatus.Connecting, statuses["id-1"])
        assertEquals(NetworkRowStatus.Running(null), statuses["id-2"])

        val ip = ipv4(10, 0, 0, 5)
        val netA = network("id-a", "net-a")
        val mapTick1 =
            projectNetworkRowStatuses(
                networks = listOf(netA),
                states =
                    mapOf(
                        "id-a" to
                            InstanceState.Running(
                                NetworkInstanceRunningInfo(
                                    running = true,
                                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                                    peers =
                                        listOf(
                                            PeerInfo(
                                                peerId = 1,
                                                conns = listOf(PeerConnInfo(stats = PeerConnStats("10", "20", "1000"))),
                                            ),
                                        ),
                                ),
                            ),
                    ),
            )
        val mapTick2 =
            projectNetworkRowStatuses(
                networks = listOf(netA),
                states =
                    mapOf(
                        "id-a" to
                            InstanceState.Running(
                                NetworkInstanceRunningInfo(
                                    running = true,
                                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                                    peers =
                                        listOf(
                                            PeerInfo(
                                                peerId = 1,
                                                conns = listOf(PeerConnInfo(stats = PeerConnStats("9999", "8888", "5000"))),
                                            ),
                                        ),
                                ),
                            ),
                    ),
            )
        assertEquals(mapTick1, mapTick2)
    }

    @Test
    fun `computeNetworksHeroSummary returns empty zeros when nothing is running`() {
        val standaloneOnly =
            listOf(
                network("id-1", "solo", enabled = true, method = NetworkingMethod.Standalone),
                network("id-2", "off", enabled = false, method = NetworkingMethod.PublicServer),
            )

        val summary = computeNetworksHeroSummary(standaloneOnly, emptyMap())

        assertEquals(0, summary.activeCount)
        assertEquals(1, summary.enabledCount)
        assertEquals(2, summary.totalCount)
        assertEquals(0, summary.runningCount)
        assertNull(summary.singleRunningIp)
        assertEquals(0, summary.nodeCount)
        assertEquals(0L, summary.rxTotal)
        assertEquals(0L, summary.txTotal)
        assertFalse(summary.requiresNetwork)
    }

    @Test
    fun `computeNetworksHeroSummary aggregates single running network with local node count`() {
        val net1 = network("id-1", "home", enabled = true, method = NetworkingMethod.PublicServer)
        val runningNoPeers =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ipv4(10, 144, 144, 1)),
                ),
            )

        val summary =
            computeNetworksHeroSummary(
                networks = listOf(net1),
                states = mapOf("id-1" to runningNoPeers),
            )

        assertEquals(1, summary.activeCount)
        assertEquals(1, summary.enabledCount)
        assertEquals(1, summary.totalCount)
        assertEquals(1, summary.runningCount)
        assertEquals("10.144.144.1", summary.singleRunningIp)
        assertEquals(1, summary.nodeCount)
        assertEquals(0L, summary.rxTotal)
        assertEquals(0L, summary.txTotal)
        assertTrue(summary.requiresNetwork)
    }

    @Test
    fun `computeNetworksHeroSummary deduplicates peer ids and sums traffic across running networks`() {
        val net1 = network("id-1", "net-1", enabled = true)
        val net2 = network("id-2", "net-2", enabled = true)
        val net3 = network("id-3", "net-3", enabled = false)

        val states =
            mapOf(
                "id-1" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            myNodeInfo = MyNodeInfo(virtualIpv4 = ipv4(10, 0, 0, 1)),
                            peers =
                                listOf(
                                    PeerInfo(
                                        peerId = 100L,
                                        conns =
                                            listOf(
                                                PeerConnInfo(stats = PeerConnStats(rxBytes = "100", txBytes = "200")),
                                                PeerConnInfo(stats = PeerConnStats(rxBytes = "50", txBytes = "75")),
                                            ),
                                    ),
                                    PeerInfo(
                                        peerId = 200L,
                                        conns =
                                            listOf(
                                                PeerConnInfo(stats = PeerConnStats(rxBytes = "300", txBytes = "400")),
                                            ),
                                    ),
                                ),
                        ),
                    ),
                "id-2" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            myNodeInfo = MyNodeInfo(virtualIpv4 = ipv4(10, 0, 1, 1)),
                            peers =
                                listOf(
                                    // Duplicate peerId 200L should be deduplicated in nodeCount,
                                    // while its connection traffic is still included in totals.
                                    PeerInfo(
                                        peerId = 200L,
                                        conns =
                                            listOf(
                                                PeerConnInfo(stats = PeerConnStats(rxBytes = "1000", txBytes = "2000")),
                                            ),
                                    ),
                                    PeerInfo(
                                        peerId = 300L,
                                        conns =
                                            listOf(
                                                PeerConnInfo(stats = null),
                                            ),
                                    ),
                                ),
                        ),
                    ),
                "id-3" to InstanceState.Starting,
            )

        val summary = computeNetworksHeroSummary(listOf(net1, net2, net3), states)

        assertEquals(3, summary.activeCount)
        assertEquals(2, summary.enabledCount)
        assertEquals(3, summary.totalCount)
        assertEquals(2, summary.runningCount)
        assertNull(summary.singleRunningIp)
        // Unique peerIds: {100, 200, 300} -> 3 + 1 local node = 4
        assertEquals(4, summary.nodeCount)
        assertEquals(1450L, summary.rxTotal)
        assertEquals(2675L, summary.txTotal)
        assertTrue(summary.requiresNetwork)
    }

    @Test
    fun `renaming a running network keeps row status running and hero activeCount accurate`() {
        val renamed = network("uuid-net-1", "Office Renamed", enabled = true)
        val runningState =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ipv4(10, 144, 144, 9)),
                ),
            )
        val states = mapOf("uuid-net-1" to runningState)

        val rowStatuses = projectNetworkRowStatuses(listOf(renamed), states)
        val summary = computeNetworksHeroSummary(listOf(renamed), states)

        assertEquals(NetworkRowStatus.Running("10.144.144.9"), rowStatuses["uuid-net-1"])
        assertEquals(1, summary.activeCount)
        assertEquals(1, summary.runningCount)
        assertEquals(1, summary.totalCount)
        assertEquals("10.144.144.9", summary.singleRunningIp)
    }

    @Test
    fun `projectActiveExitNodeBanners covers active, waiting, offline, manual routes, stopped, and poll invariance`() {
        val activeNet =
            SavedNetwork(
                id = "id-active",
                config = NetworkConfig(networkName = "office-mesh", exitNodes = listOf("10.144.144.1")),
            )
        val waitingNet =
            SavedNetwork(
                id = "id-waiting",
                config = NetworkConfig(networkName = "lab-mesh", exitNodes = listOf("10.144.144.2")),
            )
        val offlineNet =
            SavedNetwork(
                id = "id-offline",
                config = NetworkConfig(networkName = "home-mesh", exitNodes = listOf("10.144.144.9")),
            )
        val manualNet =
            SavedNetwork(
                id = "id-manual",
                config =
                    NetworkConfig(
                        networkName = "manual-mesh",
                        exitNodes = listOf("10.144.144.1"),
                        enableManualRoutes = true,
                        routes = listOf("192.168.1.0/24"),
                    ),
            )
        val stoppedNet =
            SavedNetwork(
                id = "id-stopped",
                config = NetworkConfig(networkName = "stopped-mesh", exitNodes = listOf("10.144.144.1")),
            )

        fun buildStates(
            rxBytes: String,
            latencyUs: String,
        ): Map<String, InstanceState> =
            mapOf(
                "id-active" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            routes =
                                listOf(
                                    Route(
                                        peerId = 1L,
                                        ipv4Addr = ipv4(10, 144, 144, 1),
                                        hostname = "tokyo-gw-01",
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                ),
                            peers =
                                listOf(
                                    PeerInfo(
                                        peerId = 1L,
                                        conns = listOf(PeerConnInfo(stats = PeerConnStats(rxBytes, "50", latencyUs))),
                                    ),
                                ),
                        ),
                    ),
                "id-waiting" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            routes =
                                listOf(
                                    Route(
                                        peerId = 2L,
                                        ipv4Addr = ipv4(10, 144, 144, 2),
                                        hostname = "osaka-peer",
                                        proxyCidrs = emptyList(),
                                    ),
                                ),
                        ),
                    ),
                "id-offline" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            routes = emptyList(),
                        ),
                    ),
                "id-manual" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            routes =
                                listOf(
                                    Route(
                                        peerId = 1L,
                                        ipv4Addr = ipv4(10, 144, 144, 1),
                                        hostname = "tokyo-gw-01",
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                ),
                        ),
                    ),
                "id-stopped" to InstanceState.Stopped,
            )

        val allNetworks = listOf(activeNet, waitingNet, offlineNet, manualNet, stoppedNet)
        val tick1 = projectActiveExitNodeBanners(allNetworks, buildStates(rxBytes = "100", latencyUs = "12000"))
        val tick2 = projectActiveExitNodeBanners(allNetworks, buildStates(rxBytes = "999999", latencyUs = "88000"))

        assertEquals(tick1, tick2)
        assertEquals(3, tick1.size)

        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-active",
                networkName = "office-mesh",
                peerHostname = "tokyo-gw-01",
                peerIp = "10.144.144.1",
                status = ExitNodeEffectiveStatus.ACTIVE,
                showNetworkName = true,
            ),
            tick1[0],
        )
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-waiting",
                networkName = "lab-mesh",
                peerHostname = "osaka-peer",
                peerIp = "10.144.144.2",
                status = ExitNodeEffectiveStatus.WAITING_ADVERTISE,
                showNetworkName = true,
            ),
            tick1[1],
        )
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-offline",
                networkName = "home-mesh",
                peerHostname = null,
                peerIp = "10.144.144.9",
                status = ExitNodeEffectiveStatus.OFFLINE,
                showNetworkName = true,
            ),
            tick1[2],
        )

        // Single running network omits showNetworkName
        val singleRunning =
            projectActiveExitNodeBanners(
                listOf(activeNet),
                mapOf("id-active" to buildStates("100", "12000").getValue("id-active")),
            )
        assertEquals(1, singleRunning.size)
        assertFalse(singleRunning.single().showNetworkName)
    }

    @Test
    fun `projectActiveExitNodeBanners includes local hosting, legacy dual-exit, manual routes + hosting, and stays poll-invariant`() {
        val hostingOnlyNet =
            SavedNetwork(
                id = "id-hosting",
                config = NetworkConfig(networkName = "host-mesh", enableExitNode = true),
            )
        val hostingWithManualRoutesNet =
            SavedNetwork(
                id = "id-host-manual",
                config =
                    NetworkConfig(
                        networkName = "manual-host-mesh",
                        enableExitNode = true,
                        enableManualRoutes = true,
                        routes = listOf("192.168.10.0/24"),
                        exitNodes = listOf("10.144.144.1"),
                    ),
            )
        val legacyDualExitNet =
            SavedNetwork(
                id = "id-dual",
                config =
                    NetworkConfig(
                        networkName = "dual-mesh",
                        enableExitNode = true,
                        exitNodes = listOf("10.144.144.1"),
                    ),
            )
        val stoppedHostingNet =
            SavedNetwork(
                id = "id-stopped-host",
                config = NetworkConfig(networkName = "stopped-host", enableExitNode = true),
            )

        fun buildStates(
            rxBytes: String,
            latencyUs: String,
        ): Map<String, InstanceState> =
            mapOf(
                "id-hosting" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            peers =
                                listOf(
                                    PeerInfo(
                                        peerId = 10L,
                                        conns = listOf(PeerConnInfo(stats = PeerConnStats(rxBytes, "10", latencyUs))),
                                    ),
                                ),
                        ),
                    ),
                "id-host-manual" to InstanceState.Running(NetworkInstanceRunningInfo(running = true)),
                "id-dual" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            running = true,
                            routes =
                                listOf(
                                    Route(
                                        peerId = 1L,
                                        ipv4Addr = ipv4(10, 144, 144, 1),
                                        hostname = "tokyo-gw-01",
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                ),
                        ),
                    ),
                "id-stopped-host" to InstanceState.Stopped,
            )

        val networks = listOf(hostingOnlyNet, hostingWithManualRoutesNet, legacyDualExitNet, stoppedHostingNet)
        val tick1 = projectActiveExitNodeBanners(networks, buildStates(rxBytes = "100", latencyUs = "5000"))
        val tick2 = projectActiveExitNodeBanners(networks, buildStates(rxBytes = "888888", latencyUs = "95000"))

        assertEquals(tick1, tick2)
        // Expected: hostingOnly (1), hostingWithManualRoutes (hosting only, remote skipped -> 1), legacyDualExit (remote + hosting -> 2)
        assertEquals(4, tick1.size)
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-hosting",
                networkName = "host-mesh",
                peerHostname = null,
                peerIp = "",
                status = ExitNodeEffectiveStatus.NONE,
                showNetworkName = true,
                isHostingExitNode = true,
            ),
            tick1[0],
        )
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-host-manual",
                networkName = "manual-host-mesh",
                peerHostname = null,
                peerIp = "",
                status = ExitNodeEffectiveStatus.NONE,
                showNetworkName = true,
                isHostingExitNode = true,
            ),
            tick1[1],
        )
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-dual",
                networkName = "dual-mesh",
                peerHostname = "tokyo-gw-01",
                peerIp = "10.144.144.1",
                status = ExitNodeEffectiveStatus.ACTIVE,
                showNetworkName = true,
                isHostingExitNode = false,
            ),
            tick1[2],
        )
        assertEquals(
            ActiveExitNodeBanner(
                savedNetworkId = "id-dual",
                networkName = "dual-mesh",
                peerHostname = null,
                peerIp = "",
                status = ExitNodeEffectiveStatus.NONE,
                showNetworkName = true,
                isHostingExitNode = true,
            ),
            tick1[3],
        )

        // Single running network hosting locally omits showNetworkName
        val singleHosting =
            projectActiveExitNodeBanners(
                listOf(hostingOnlyNet),
                mapOf("id-hosting" to buildStates("100", "5000").getValue("id-hosting")),
            )
        assertEquals(1, singleHosting.size)
        assertTrue(singleHosting.single().isHostingExitNode)
        assertFalse(singleHosting.single().showNetworkName)
    }

    @Test
    fun `matchesSearchQuery matches all network fields case-insensitively`() {
        val net =
            SavedNetwork(
                id = "net-office",
                config =
                    NetworkConfig(
                        networkName = "Office-Prod",
                        hostname = "Workstation-01",
                        virtualIpv4 = "10.144.0.8",
                        publicServerUrl = "tcp://relay.example.com:11010",
                        peerUrls = listOf("udp://peer.homelab.internal:11010"),
                    ),
            )

        assertTrue(net.matchesSearchQuery(""))
        assertTrue(net.matchesSearchQuery("   "))
        assertTrue(net.matchesSearchQuery("office"))
        assertTrue(net.matchesSearchQuery("PROD"))
        assertTrue(net.matchesSearchQuery("workstation"))
        assertTrue(net.matchesSearchQuery("10.144.0"))
        assertTrue(net.matchesSearchQuery("RELAY.EXAMPLE.COM"))
        assertTrue(net.matchesSearchQuery("homelab.internal"))
        assertFalse(net.matchesSearchQuery("staging"))

        val dhcpNet =
            SavedNetwork(
                id = "net-dhcp",
                config = NetworkConfig(networkName = "dhcp-mesh", virtualIpv4 = null),
            )
        assertTrue(dhcpNet.matchesSearchQuery("10.126.9.4", NetworkRowStatus.Running("10.126.9.4")))
        assertFalse(dhcpNet.matchesSearchQuery("10.126.9.4", NetworkRowStatus.Stopped))
    }

    @Test
    fun `filterAndSortNetworks covers all four sort modes with deterministic tie-breaking`() {
        val n1 =
            SavedNetwork(
                id = "id-b",
                config = NetworkConfig(networkName = "beta"),
                enabled = false,
                createdAt = 200L,
                lastUsedAt = 1000L,
            )
        val n2 =
            SavedNetwork(
                id = "id-a",
                config = NetworkConfig(networkName = "Alpha"),
                enabled = true,
                createdAt = 200L,
                lastUsedAt = 3000L,
            )
        val n3 =
            SavedNetwork(
                id = "id-c",
                config = NetworkConfig(networkName = "alpha"),
                enabled = true,
                createdAt = 100L,
                lastUsedAt = 0L,
            )
        val n4 =
            SavedNetwork(
                id = "id-d",
                config = NetworkConfig(networkName = "gamma"),
                enabled = true,
                createdAt = 300L,
                lastUsedAt = 3000L,
            )
        val all = listOf(n1, n2, n3, n4)
        val statuses =
            mapOf(
                "id-b" to NetworkRowStatus.Stopped,
                "id-a" to NetworkRowStatus.Connecting,
                "id-c" to NetworkRowStatus.Stopped,
                "id-d" to NetworkRowStatus.Running("10.144.0.1"),
            )

        // Created: createdAt asc, then id asc (id-c@100, id-a@200, id-b@200, id-d@300)
        assertEquals(
            listOf("id-c", "id-a", "id-b", "id-d"),
            filterAndSortNetworks(all, "", NetworkSortMode.Created, statuses).map { it.id },
        )

        // Name: case-insensitive name asc, then createdAt asc, then id asc (alpha@100, Alpha@200, beta, gamma)
        assertEquals(
            listOf("id-c", "id-a", "id-b", "id-d"),
            filterAndSortNetworks(all, "", NetworkSortMode.Name, statuses).map { it.id },
        )

        // ActiveFirst: Running (id-d) -> Connecting (id-a) -> enabled Stopped (id-c) -> disabled Stopped (id-b)
        assertEquals(
            listOf("id-d", "id-a", "id-c", "id-b"),
            filterAndSortNetworks(all, "", NetworkSortMode.ActiveFirst, statuses).map { it.id },
        )

        // RecentlyUsed: lastUsedAt desc (id-a@3000 & createdAt 200 before id-d@3000 & createdAt 300), then id-b@1000, id-c@0
        assertEquals(
            listOf("id-a", "id-d", "id-b", "id-c"),
            filterAndSortNetworks(all, "", NetworkSortMode.RecentlyUsed, statuses).map { it.id },
        )

        // Combined query + sort: only "alpha" networks remain, sorted by RecentlyUsed
        assertEquals(
            listOf("id-a", "id-c"),
            filterAndSortNetworks(all, "  ALPHA ", NetworkSortMode.RecentlyUsed, statuses).map { it.id },
        )
    }

    @Test
    fun `selection scoping helpers prune off-filter networks and compute allSelected strictly from displayedNetworks`() {
        val dhcpRunning =
            SavedNetwork(
                id = "id-dhcp",
                config = NetworkConfig(networkName = "dhcp-mesh", virtualIpv4 = null),
            )
        val staticMatch =
            SavedNetwork(
                id = "id-static",
                config = NetworkConfig(networkName = "static-mesh", virtualIpv4 = "10.126.9.8"),
            )
        val other =
            SavedNetwork(
                id = "id-other",
                config = NetworkConfig(networkName = "other-mesh", virtualIpv4 = "10.99.0.1"),
            )
        val all = listOf(dhcpRunning, staticMatch, other)

        // Initially both dhcpRunning (via runtime IP) and staticMatch match "10.126.9"
        val displayedWhileRunning =
            filterAndSortNetworks(
                networks = all,
                query = "10.126.9",
                sortMode = NetworkSortMode.Created,
                rowStatuses =
                    mapOf(
                        dhcpRunning.id to NetworkRowStatus.Running("10.126.9.4"),
                        staticMatch.id to NetworkRowStatus.Stopped,
                        other.id to NetworkRowStatus.Stopped,
                    ),
            )
        assertEquals(listOf("id-dhcp", "id-static"), displayedWhileRunning.map { it.id })

        val selectedBoth = setOf("id-dhcp", "id-static")
        assertTrue(isAllDisplayedSelected(displayedWhileRunning, selectedBoth))
        assertEquals(
            listOf("id-dhcp", "id-static"),
            selectedDisplayedNetworks(displayedWhileRunning, selectedBoth).map { it.id },
        )

        // When dhcpRunning stops, it leaves displayedNetworks and must be pruned from selection
        val displayedAfterStop =
            filterAndSortNetworks(
                networks = all,
                query = "10.126.9",
                sortMode = NetworkSortMode.Created,
                rowStatuses =
                    mapOf(
                        dhcpRunning.id to NetworkRowStatus.Stopped,
                        staticMatch.id to NetworkRowStatus.Stopped,
                        other.id to NetworkRowStatus.Stopped,
                    ),
            )
        assertEquals(listOf("id-static"), displayedAfterStop.map { it.id })
        assertEquals(setOf("id-static"), pruneSelectedIds(selectedBoth, displayedAfterStop))
        assertEquals(
            listOf("id-static"),
            selectedDisplayedNetworks(displayedAfterStop, selectedBoth).map { it.id },
        )

        // Off-filter IDs alone never satisfy isAllDisplayedSelected even if selectedIds.size >= displayed.size
        assertFalse(isAllDisplayedSelected(displayedAfterStop, setOf("id-dhcp", "id-other")))
        assertFalse(isAllDisplayedSelected(emptyList(), setOf("id-static")))
        assertEquals(emptySet<String>(), pruneSelectedIds(selectedBoth, emptyList()))
    }

    @Test
    fun `networkSortComparator keeps pinned networks above unpinned across all five sort modes`() {
        val pinnedOld =
            SavedNetwork(
                id = "id-p1",
                config = NetworkConfig(networkName = "Zulu"),
                enabled = false,
                createdAt = 500L,
                lastUsedAt = 100L,
                isPinned = true,
                sortOrder = 2,
            )
        val pinnedNew =
            SavedNetwork(
                id = "id-p2",
                config = NetworkConfig(networkName = "Alpha"),
                enabled = true,
                createdAt = 600L,
                lastUsedAt = 200L,
                isPinned = true,
                sortOrder = 0,
            )
        val unpinnedRunning =
            SavedNetwork(
                id = "id-u1",
                config = NetworkConfig(networkName = "AAA-Running"),
                enabled = true,
                createdAt = 100L,
                lastUsedAt = 9_999L,
                isPinned = false,
                sortOrder = 3,
            )
        val unpinnedDefaultB =
            SavedNetwork(
                id = "id-u3",
                config = NetworkConfig(networkName = "Beta"),
                enabled = false,
                createdAt = 200L,
                lastUsedAt = 500L,
                isPinned = false,
                sortOrder = Int.MAX_VALUE,
            )
        val unpinnedDefaultA =
            SavedNetwork(
                id = "id-u2",
                config = NetworkConfig(networkName = "Gamma"),
                enabled = false,
                createdAt = 200L,
                lastUsedAt = 500L,
                isPinned = false,
                sortOrder = Int.MAX_VALUE,
            )
        val all = listOf(unpinnedRunning, unpinnedDefaultB, pinnedOld, unpinnedDefaultA, pinnedNew)
        val statuses =
            mapOf(
                "id-p1" to NetworkRowStatus.Stopped,
                "id-p2" to NetworkRowStatus.Stopped,
                "id-u1" to NetworkRowStatus.Running("10.144.0.1"),
                "id-u2" to NetworkRowStatus.Stopped,
                "id-u3" to NetworkRowStatus.Stopped,
            )

        // Created: pinned first (p1@500, p2@600), then unpinned (u1@100, u2@200, u3@200)
        assertEquals(
            listOf("id-p1", "id-p2", "id-u1", "id-u2", "id-u3"),
            filterAndSortNetworks(all, "", NetworkSortMode.Created, statuses).map { it.id },
        )

        // Name: pinned first (Alpha, Zulu), then unpinned (AAA-Running, Beta, Gamma)
        assertEquals(
            listOf("id-p2", "id-p1", "id-u1", "id-u3", "id-u2"),
            filterAndSortNetworks(all, "", NetworkSortMode.Name, statuses).map { it.id },
        )

        // ActiveFirst: pinned first (enabled p2 before disabled p1), then unpinned (Running u1 before disabled u2, u3)
        assertEquals(
            listOf("id-p2", "id-p1", "id-u1", "id-u2", "id-u3"),
            filterAndSortNetworks(all, "", NetworkSortMode.ActiveFirst, statuses).map { it.id },
        )

        // RecentlyUsed: pinned first (p2@200, p1@100), then unpinned (u1@9999, u2@500, u3@500)
        assertEquals(
            listOf("id-p2", "id-p1", "id-u1", "id-u2", "id-u3"),
            filterAndSortNetworks(all, "", NetworkSortMode.RecentlyUsed, statuses).map { it.id },
        )

        // Custom: pinned first by sortOrder (p2@0, p1@2), then unpinned by sortOrder (u1@3, then MAX_VALUE tied by createdAt/id -> u2, u3)
        assertEquals(
            listOf("id-p2", "id-p1", "id-u1", "id-u2", "id-u3"),
            filterAndSortNetworks(all, "", NetworkSortMode.Custom, statuses).map { it.id },
        )
    }

    @Test
    fun `reorder helpers restrict moves to pin group and compute minimal sortOrder updates`() {
        val p1 = network("p1", "Pin 1").copy(isPinned = true, sortOrder = 0)
        val p2 = network("p2", "Pin 2").copy(isPinned = true, sortOrder = 1)
        val u1 = network("u1", "Unpin 1").copy(isPinned = false, sortOrder = 2)
        val u2 = network("u2", "Unpin 2").copy(isPinned = false, sortOrder = Int.MAX_VALUE)
        val list = listOf(p1, p2, u1, u2)

        // Within pinned group
        assertTrue(canSwapNetworkOrder(list, 0, 1))
        assertTrue(canSwapNetworkOrder(list, 1, 0))
        // Cross-group swap forbidden
        assertFalse(canSwapNetworkOrder(list, 1, 2))
        assertFalse(canSwapNetworkOrder(list, 2, 1))
        // Within unpinned group
        assertTrue(canSwapNetworkOrder(list, 2, 3))
        // Out of bounds / same index
        assertFalse(canSwapNetworkOrder(list, -1, 0))
        assertFalse(canSwapNetworkOrder(list, 0, 0))
        assertFalse(canSwapNetworkOrder(list, 3, 4))

        // moveNetworkInGroup respects pin boundaries
        assertNull(moveNetworkInGroup(list, "p1", -1))
        assertNull(moveNetworkInGroup(list, "p2", 1))
        assertNull(moveNetworkInGroup(list, "u1", -1))
        assertNull(moveNetworkInGroup(list, "u2", 1))

        val swappedPinned = requireNotNull(moveNetworkInGroup(list, "p2", -1))
        assertEquals(listOf("p2", "p1", "u1", "u2"), swappedPinned.map { it.id })

        val changed = buildReorderedNetworks(swappedPinned)
        // p2 (1->0), p1 (0->1), u2 (MAX_VALUE->3) changed; u1 stayed at 2
        assertEquals(listOf("p2" to 0, "p1" to 1, "u2" to 3), changed.map { it.id to it.sortOrder })
    }
}
