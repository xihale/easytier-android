package com.easytier.android.ui.screens.status

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.LatencyTier
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NatType
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerFeatureFlag
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.PeerLatencyBadge
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.StunInfo
import com.easytier.android.data.model.TunnelInfo
import com.easytier.android.data.model.UrlValue
import com.easytier.android.data.model.peerRoutePairs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class StatusProjectionTest {
    private fun makeRoute(
        peerId: Long,
        ipAddr: Long? = 0x0A909000L + peerId,
        hostname: String = "host-$peerId",
        cost: Long = 1L,
        nextHopPeerId: Long = peerId,
        pathLatency: Long = 20L,
        isPublicServer: Boolean = false,
        proxyCidrs: List<String> = emptyList(),
    ): Route =
        Route(
            peerId = peerId,
            ipv4Addr = ipAddr?.let { Ipv4Inet(address = Ipv4Addr(it), networkLength = 24) },
            nextHopPeerId = nextHopPeerId,
            cost = cost,
            pathLatency = pathLatency,
            hostname = hostname,
            proxyCidrs = proxyCidrs,
            featureFlag = if (isPublicServer) PeerFeatureFlag(isPublicServer = true) else null,
        )

    private fun makePeer(
        peerId: Long,
        latencyUs: Long = 15_000L,
        rxBytes: Long = 1000L,
        txBytes: Long = 2000L,
        proto: String = "udp",
    ): PeerInfo =
        PeerInfo(
            peerId = peerId,
            conns =
                listOf(
                    PeerConnInfo(
                        connId = "conn-$peerId",
                        tunnel = TunnelInfo(tunnelType = proto),
                        stats =
                            PeerConnStats(
                                rxBytes = rxBytes.toString(),
                                txBytes = txBytes.toString(),
                                latencyUs = latencyUs.toString(),
                            ),
                    ),
                ),
        )

    @Test
    fun `PeerRowUiModel equality skips unchanged peers when only one peer changes latency`() {
        val routesTick1 = (1L..20L).map { id -> makeRoute(peerId = id) }
        val peersTick1 = (1L..20L).map { id -> makePeer(peerId = id, latencyUs = 25_000L) }
        val stateTick1 =
            mapOf(
                "mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(hostname = "self", peerId = 999L),
                            routes = routesTick1,
                            peers = peersTick1,
                            running = true,
                        ),
                    ),
            )

        // Fresh instances on tick 2 (mirroring JSON decode in EasyTierEngine.pollOnce),
        // with only peer 5 changing latency and peer 1 changing rxBytes (not displayed in PeerRow).
        val routesTick2 = (1L..20L).map { id -> makeRoute(peerId = id) }
        val peersTick2 =
            (1L..20L).map { id ->
                makePeer(
                    peerId = id,
                    latencyUs = if (id == 5L) 120_000L else 25_000L,
                    rxBytes = if (id == 1L) 999_999L else 1000L,
                )
            }
        val stateTick2 =
            mapOf(
                "mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(hostname = "self", peerId = 999L),
                            routes = routesTick2,
                            peers = peersTick2,
                            running = true,
                        ),
                    ),
            )

        val ui1 = projectStatusUiState(stateTick1)
        val ui2 = projectStatusUiState(stateTick2)

        assertEquals(20, ui1.peers.size)
        assertEquals(20, ui2.peers.size)
        for (i in ui1.peers.indices) {
            val before = ui1.peers[i]
            val after = ui2.peers[i]
            if (before.peerId == 5L) {
                assertNotEquals("Peer 5 latency changed and must differ", before, after)
                assertEquals(PeerLatencyBadge(false, 120L, LatencyTier.FAIR), after.latencyBadge)
            } else {
                assertEquals("Unchanged peer ${before.peerId} must be structurally equal", before, after)
            }
        }
        val traffic1 = projectStatusTrafficSummary(stateTick1)
        val traffic2 = projectStatusTrafficSummary(stateTick2)
        assertTrue(traffic2.rxTotal > traffic1.rxTotal)
    }

    @Test
    fun `projectStatusUiState preserves exact peerRoutePairs sort order and multi-network sorting`() {
        val infoB =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 10L, ipAddr = 0x0A000014L, isPublicServer = false), // 10.0.0.20
                        makeRoute(peerId = 11L, ipAddr = null, isPublicServer = false), // null IP -> last
                        makeRoute(peerId = 12L, ipAddr = 0x0A000005L, isPublicServer = false), // 10.0.0.5
                        makeRoute(peerId = 13L, ipAddr = 0x0A000064L, isPublicServer = true), // public server -> first
                    ),
                peers = listOf(makePeer(peerId = 12L, latencyUs = 40_000L)),
                running = true,
            )
        val infoA =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, ipAddr = 0x0A000002L, hostname = "", cost = 2L, nextHopPeerId = 2L),
                    ),
                peers = emptyList(),
                running = true,
            )

        val projected =
            projectStatusUiState(
                mapOf(
                    "net-b" to InstanceState.Running(infoB),
                    "net-a" to InstanceState.Running(infoA),
                ),
            )

        // Networks sorted alphabetically: net-a first, then net-b.
        assertEquals(listOf("net-a", "net-b"), projected.runningNetworks)
        assertTrue(projected.peers.all { it.showNetworkName })

        // net-a peer falls back to "peer-1" when hostname is blank.
        val netAPeer = projected.peers.first()
        assertEquals("net-a-1", netAPeer.key)
        assertEquals("peer-1", netAPeer.hostname)
        assertFalse(netAPeer.isDirect)

        // net-b peers preserve exact peerRoutePairs() order.
        val expectedNetBOrder = infoB.peerRoutePairs().map { it.route.peerId }
        val actualNetBOrder = projected.peers.drop(1).map { it.peerId }
        assertEquals(listOf(13L, 12L, 10L, 11L), expectedNetBOrder)
        assertEquals(expectedNetBOrder, actualNetBOrder)
        // Null IP stays null (not "--") so long-press does not copy placeholder text.
        assertNull(projected.peers.last().ip)
    }

    @Test
    fun `resolvePeerDetail resolves nextHopHostname on demand and returns null for unknown peer`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, hostname = "gateway"),
                        makeRoute(peerId = 2L, hostname = "", cost = 2L, nextHopPeerId = 1L),
                    ),
                peers = listOf(makePeer(peerId = 1L, rxBytes = 500L, txBytes = 700L)),
                running = true,
            )
        val states = mapOf("office" to InstanceState.Running(info))
        val uiState = projectStatusUiState(states)
        val traffic = projectStatusTrafficSummary(states)

        // Dialog closed: StatusUiState carries no hostname map.
        assertEquals(2, uiState.peers.size)
        assertEquals(500L, traffic.rxTotal)
        assertEquals(700L, traffic.txTotal)
        assertTrue(uiState.hasDirectPeer)

        // Dialog opened: resolvePeerDetailFromStates resolves only the single nextHopHostname and Pair on demand.
        val detail = resolvePeerDetailFromStates(states, "office", 2L)
        assertNotNull(detail)
        assertEquals("office", detail!!.network)
        assertEquals(2L, detail.pair.route.peerId)
        assertEquals("gateway", detail.nextHopHostname)

        // Direct peer does not resolve a nextHopHostname.
        val directDetail = resolvePeerDetailFromStates(states, "office", 1L)
        assertNotNull(directDetail)
        assertNull(directDetail!!.nextHopHostname)

        // Missing peer or network returns null safely.
        assertNull(resolvePeerDetailFromStates(states, "office", 999L))
        assertNull(resolvePeerDetailFromStates(states, "unknown", 1L))
    }

    @Test
    fun `empty states capture starting and error metadata`() {
        val startingState = projectStatusUiState(mapOf("m" to InstanceState.Starting))
        assertFalse(startingState.hasRunningNetworks)
        assertTrue(startingState.isStarting)
        assertNull(startingState.errorMessage)

        val errorState = projectStatusUiState(mapOf("m" to InstanceState.Error("boom")))
        assertFalse(errorState.hasRunningNetworks)
        assertFalse(errorState.isStarting)
        assertEquals("boom", errorState.errorMessage)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `projection flow executes mapLatest on background dispatcher`() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val projectionThread = AtomicReference<String>()
            val source =
                MutableStateFlow<Map<String, InstanceState>>(
                    mapOf(
                        "mesh" to
                            InstanceState.Running(
                                NetworkInstanceRunningInfo(
                                    routes = listOf(makeRoute(peerId = 1L)),
                                    peers = listOf(makePeer(peerId = 1L)),
                                    running = true,
                                ),
                            ),
                    ),
                )

            val projected =
                withTimeout(5_000) {
                    source
                        .mapLatest { stateMap ->
                            projectionThread.set(Thread.currentThread().name)
                            projectStatusUiState(stateMap)
                        }.flowOn(Dispatchers.Default)
                        .first { it.peers.isNotEmpty() }
                }

            assertEquals(1, projected.peers.size)
            assertNotEquals(
                "Projection should run off caller thread ($callerThread)",
                callerThread,
                projectionThread.get(),
            )
        }

    @Test
    fun `projectStatusUiState ranks exit-capable peers first, excludes invalid IPv4, and matches active exit node`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, ipAddr = 0x0A909002L, hostname = "regular-peer"),
                        makeRoute(peerId = 2L, ipAddr = null, hostname = "no-ip-peer", proxyCidrs = listOf("0.0.0.0/0")),
                        makeRoute(peerId = 3L, ipAddr = 0L, hostname = "zero-ip-peer", proxyCidrs = listOf("0.0.0.0/0")),
                        makeRoute(
                            peerId = 4L,
                            ipAddr = 0x0A909005L,
                            hostname = "exit-gw",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                        makeRoute(
                            peerId = 5L,
                            ipAddr = 0x0A909006L,
                            hostname = "split-gw",
                            proxyCidrs = listOf("192.168.1.0/24->0.0.0.0/1"),
                        ),
                    ),
                peers = listOf(makePeer(peerId = 4L, latencyUs = 18_000L)),
                running = true,
            )
        // Match strictly by peer IPv4 address (mirrors TunRoutePlanner.matchesExitNode)
        val saved =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "mesh",
                        exitNodes = listOf("10.144.144.5"),
                    ),
            )

        val projected =
            projectStatusUiState(
                states = mapOf("mesh" to InstanceState.Running(info)),
                savedNetworks = listOf(saved),
            )

        assertEquals(1, projected.exitNodes.size)
        val group = projected.exitNodes.single()
        assertEquals("mesh", group.network)
        assertEquals("net-1", group.savedNetworkId)
        assertEquals("exit-gw", group.activePeerHostname)
        assertEquals("10.144.144.5", group.activePeerIp)
        assertFalse(group.manualRoutesActive)

        // Exit-capable peers (exit-gw, split-gw) ranked before regular-peer; null/0.0.0.0 excluded.
        assertEquals(listOf("exit-gw", "split-gw", "regular-peer"), group.candidates.map { it.hostname })
        assertTrue(group.candidates[0].isExitCapable)
        assertTrue(group.candidates[0].isSelected)
        assertTrue(group.candidates[1].isExitCapable)
        assertFalse(group.candidates[1].isSelected)
        assertFalse(group.candidates[2].isExitCapable)
        assertFalse(group.candidates[2].isSelected)
    }

    @Test
    fun `projectStatusUiState does not mark peer spoofing exit node IP via hostname as selected`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(
                            peerId = 1L,
                            ipAddr = 0x0A909063L, // 10.144.144.99
                            hostname = "10.144.144.1",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val saved =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "mesh",
                        exitNodes = listOf("10.144.144.1"),
                    ),
            )

        val projected =
            projectStatusUiState(
                states = mapOf("mesh" to InstanceState.Running(info)),
                savedNetworks = listOf(saved),
            )

        val group = projected.exitNodes.single()
        assertNull(group.activePeerHostname)
        assertNull(group.activePeerIp)
        assertEquals(1, group.candidates.size)
        assertFalse(group.candidates.single().isSelected)
    }

    @Test
    fun `projectStatusUiState flags manualRoutesActive only when enableManualRoutes and routes are non-empty`() {
        val info =
            NetworkInstanceRunningInfo(
                routes = listOf(makeRoute(peerId = 1L, ipAddr = 0x0A909005L, hostname = "gw", proxyCidrs = listOf("0.0.0.0/0"))),
                running = true,
            )
        val manualActive =
            SavedNetwork(
                id = "a",
                config =
                    NetworkConfig(
                        networkName = "net-a",
                        enableManualRoutes = true,
                        routes = listOf("10.0.0.0/8"),
                        exitNodes = listOf("10.144.144.5"),
                    ),
            )
        val manualEmpty =
            SavedNetwork(
                id = "b",
                config =
                    NetworkConfig(
                        networkName = "net-b",
                        enableManualRoutes = true,
                        routes = emptyList(),
                        exitNodes = listOf("10.144.144.5/24"),
                    ),
            )

        val projected =
            projectStatusUiState(
                states =
                    mapOf(
                        "net-b" to InstanceState.Running(info),
                        "net-a" to InstanceState.Running(info),
                    ),
                savedNetworks = listOf(manualActive, manualEmpty),
            )

        assertEquals(listOf("net-a", "net-b"), projected.exitNodes.map { it.network })
        assertTrue(projected.exitNodes[0].manualRoutesActive)
        assertEquals(ExitNodeEffectiveStatus.OVERRIDDEN_BY_MANUAL_ROUTES, projected.exitNodes[0].status)
        assertEquals("10.144.144.5", projected.exitNodes[0].activePeerIp)
        assertFalse(projected.exitNodes[1].manualRoutesActive)
        // CIDR entry in config.exitNodes still matches live peer via TunRoutePlanner.matchesExitNode
        assertEquals("10.144.144.5", projected.exitNodes[1].activePeerIp)
        assertEquals(ExitNodeEffectiveStatus.ACTIVE, projected.exitNodes[1].status)
    }

    @Test
    fun `applyExitNodeSelection persists valid IPv4, clears on null, and guards invalid or manual-route configs`() =
        runBlocking {
            var stored =
                SavedNetwork(
                    id = "id-1",
                    config = NetworkConfig(networkName = "mesh"),
                )
            val reloaded = mutableListOf<SavedNetwork>()

            // 1. Select valid IPv4 -> persists listOf(ip) and reloads single network.
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = null),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.144.5",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(listOf("10.144.144.5"), stored.config.exitNodes)
            assertEquals(1, reloaded.size)

            // 2. Selecting same IPv4 again is a no-op.
            assertEquals(
                ExitNodeMutationResult.NoOp,
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.144.5",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(1, reloaded.size)

            // 3. Invalid IPv4 is rejected without touching repository or controller.
            assertEquals(
                ExitNodeMutationResult.InvalidAddress,
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "not-an-ip",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(listOf("10.144.144.5"), stored.config.exitNodes)
            assertEquals(1, reloaded.size)

            // 4. Selecting null (None) clears exitNodes, returns previousExitNode, and reloads.
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = "10.144.144.5"),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = null,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertNull(stored.config.exitNodes)
            assertEquals(2, reloaded.size)

            // 5. Reload failure surfaces ReloadFailed instead of Applied.
            assertEquals(
                ExitNodeMutationResult.ReloadFailed("engine boom"),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.144.5",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.failure(IllegalStateException("engine boom"))
                    },
                ),
            )
            assertEquals(3, reloaded.size)

            // 6. Manual routes override blocks automatic switching.
            stored =
                stored.copy(
                    config =
                        stored.config.copy(
                            exitNodes = null,
                            enableManualRoutes = true,
                            routes = listOf("192.168.1.0/24"),
                        ),
                )
            assertEquals(
                ExitNodeMutationResult.ManualRoutesActive,
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.144.5",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertNull(stored.config.exitNodes)
            assertEquals(3, reloaded.size)
        }

    @Test
    fun `projectStatusUiState groups remote non-default subnets, excludes defaults, and omits zero-subnet networks`() {
        val officeInfo =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(
                            peerId = 1L,
                            ipAddr = 0x0A909005L,
                            hostname = "office-gw",
                            cost = 1L,
                            nextHopPeerId = 1L,
                            proxyCidrs = listOf("0.0.0.0/0", "10.50.0.0/16", "127.0.0.0/8"),
                        ),
                        makeRoute(
                            peerId = 2L,
                            ipAddr = 0x0A909006L,
                            hostname = "home-router",
                            cost = 1L,
                            nextHopPeerId = 2L,
                            proxyCidrs = listOf("192.168.1.9/24", "192.168.99.0/24->172.16.20.5/24"),
                        ),
                    ),
                running = true,
            )
        val noSubnetInfo =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(
                            peerId = 3L,
                            ipAddr = 0x0A909007L,
                            hostname = "exit-only",
                            cost = 1L,
                            nextHopPeerId = 3L,
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val savedOffice =
            SavedNetwork(
                id = "n1",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        acceptPeerSubnets = true,
                        excludedPeerSubnets = listOf("192.168.1.0/24"),
                    ),
            )
        val savedNoSubnet = SavedNetwork(id = "n2", config = NetworkConfig(networkName = "exit-only-net"))

        val projected =
            projectStatusUiState(
                states =
                    mapOf(
                        "office-mesh" to InstanceState.Running(officeInfo),
                        "exit-only-net" to InstanceState.Running(noSubnetInfo),
                    ),
                savedNetworks = listOf(savedOffice, savedNoSubnet),
            )

        assertEquals(1, projected.subnetRoutes.size)
        val group = projected.subnetRoutes.single()
        assertEquals("office-mesh", group.network)
        assertTrue(group.acceptPeerSubnets)
        assertFalse(group.manualRoutesActive)
        assertEquals(3, group.totalCount)
        assertEquals(2, group.activeCount)
        assertEquals(
            listOf("10.50.0.0/16", "172.16.20.0/24", "192.168.1.0/24"),
            group.routes.map { it.cidr },
        )
        assertFalse(group.routes[0].isExcluded)
        assertEquals(listOf("office-gw"), group.routes[0].advertisingPeers)
        assertFalse(group.routes[1].isExcluded)
        assertEquals(listOf("home-router"), group.routes[1].advertisingPeers)
        assertTrue(group.routes[2].isExcluded)
        assertEquals(listOf("home-router"), group.routes[2].advertisingPeers)
    }

    @Test
    fun `applyAcceptPeerSubnets and applyToggleExcludedSubnet persist normalized config and guard manual routes`() =
        runBlocking {
            var stored = SavedNetwork(id = "n1", config = NetworkConfig(networkName = "office-mesh"))
            val updatedList = mutableListOf<SavedNetwork>()

            // 1. Exclude a single CIDR (normalizes host bits)
            assertTrue(
                applyToggleExcludedSubnet(
                    networkName = "office-mesh",
                    cidr = "192.168.1.42/24",
                    included = false,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    updateSubnetRouting = { updatedList.add(it) },
                ),
            )
            assertEquals(listOf("192.168.1.0/24"), stored.config.excludedPeerSubnets)
            assertEquals(1, updatedList.size)

            // 2. Re-including removes it
            assertTrue(
                applyToggleExcludedSubnet(
                    networkName = "office-mesh",
                    cidr = "192.168.1.0/24",
                    included = true,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    updateSubnetRouting = { updatedList.add(it) },
                ),
            )
            assertEquals(emptyList<String>(), stored.config.excludedPeerSubnets)
            assertEquals(2, updatedList.size)

            // 3. Disabling acceptPeerSubnets persists and triggers TUN update
            assertTrue(
                applyAcceptPeerSubnets(
                    networkName = "office-mesh",
                    accept = false,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    updateSubnetRouting = { updatedList.add(it) },
                ),
            )
            assertFalse(stored.config.acceptPeerSubnets)
            assertEquals(3, updatedList.size)

            // 4. Manual routes override blocks both master toggle and per-CIDR toggle
            stored =
                stored.copy(
                    config = stored.config.copy(enableManualRoutes = true, routes = listOf("10.0.0.0/8")),
                )
            assertFalse(
                applyAcceptPeerSubnets(
                    networkName = "office-mesh",
                    accept = true,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    updateSubnetRouting = { updatedList.add(it) },
                ),
            )
            assertFalse(
                applyToggleExcludedSubnet(
                    networkName = "office-mesh",
                    cidr = "192.168.1.0/24",
                    included = false,
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    updateSubnetRouting = { updatedList.add(it) },
                ),
            )
            assertEquals(3, updatedList.size)
        }

    @Test
    fun `applyAcceptPeerSubnets and applyToggleExcludedSubnet match by savedNetworkId first and fallback only when null`() =
        runBlocking {
            val netA = SavedNetwork(id = "id-a", config = NetworkConfig(networkName = "shared-mesh"))
            val netB = SavedNetwork(id = "id-b", config = NetworkConfig(networkName = "shared-mesh"))
            val store = linkedMapOf(netA.id to netA, netB.id to netB)
            val tunUpdates = mutableListOf<SavedNetwork>()

            // 1. Target netB explicitly by savedNetworkId despite identical networkName
            assertTrue(
                applyAcceptPeerSubnets(
                    networkName = "shared-mesh",
                    accept = false,
                    savedNetworkId = "id-b",
                    loadSavedNetworks = { store.values.toList() },
                    saveNetwork = { store[it.id] = it },
                    updateSubnetRouting = { tunUpdates.add(it) },
                ),
            )
            assertTrue(store.getValue("id-a").config.acceptPeerSubnets)
            assertFalse(store.getValue("id-b").config.acceptPeerSubnets)
            assertEquals("id-b", tunUpdates.last().id)

            // 2. Toggle excluded CIDR on netB by savedNetworkId without affecting netA
            assertTrue(
                applyToggleExcludedSubnet(
                    networkName = "shared-mesh",
                    cidr = "192.168.50.9/24",
                    included = false,
                    savedNetworkId = "id-b",
                    loadSavedNetworks = { store.values.toList() },
                    saveNetwork = { store[it.id] = it },
                    updateSubnetRouting = { tunUpdates.add(it) },
                ),
            )
            assertEquals(emptyList<String>(), store.getValue("id-a").config.excludedPeerSubnets)
            assertEquals(listOf("192.168.50.0/24"), store.getValue("id-b").config.excludedPeerSubnets)

            // 3. Unknown non-null savedNetworkId returns false and does NOT fall back to networkName
            assertFalse(
                applyAcceptPeerSubnets(
                    networkName = "shared-mesh",
                    accept = false,
                    savedNetworkId = "missing-id",
                    loadSavedNetworks = { store.values.toList() },
                    saveNetwork = { store[it.id] = it },
                    updateSubnetRouting = { tunUpdates.add(it) },
                ),
            )
            assertFalse(
                applyToggleExcludedSubnet(
                    networkName = "shared-mesh",
                    cidr = "10.88.0.0/16",
                    included = false,
                    savedNetworkId = "missing-id",
                    loadSavedNetworks = { store.values.toList() },
                    saveNetwork = { store[it.id] = it },
                    updateSubnetRouting = { tunUpdates.add(it) },
                ),
            )
            assertTrue(store.getValue("id-a").config.acceptPeerSubnets)
            assertEquals(emptyList<String>(), store.getValue("id-a").config.excludedPeerSubnets)

            // 4. Null savedNetworkId falls back to matching by networkName (hits netA first)
            assertTrue(
                applyToggleExcludedSubnet(
                    networkName = "shared-mesh",
                    cidr = "10.88.0.0/16",
                    included = false,
                    savedNetworkId = null,
                    loadSavedNetworks = { store.values.toList() },
                    saveNetwork = { store[it.id] = it },
                    updateSubnetRouting = { tunUpdates.add(it) },
                ),
            )
            assertEquals(listOf("10.88.0.0/16"), store.getValue("id-a").config.excludedPeerSubnets)
        }

    @Test
    fun `filterPeers matches hostname ip network and protoLabel case-insensitively and filters by connection type`() {
        val officeInfo =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, ipAddr = 0x0A000002L, hostname = "MacBook-Pro", cost = 1L, nextHopPeerId = 1L),
                        makeRoute(peerId = 2L, ipAddr = 0x0A000003L, hostname = "nas-box", cost = 2L, nextHopPeerId = 1L),
                        makeRoute(
                            peerId = 3L,
                            ipAddr = 0x0A000064L,
                            hostname = "Public-Relay",
                            cost = 1L,
                            nextHopPeerId = 3L,
                            isPublicServer = true,
                        ),
                    ),
                peers =
                    listOf(
                        makePeer(peerId = 1L, proto = "udp"),
                        makePeer(peerId = 3L, proto = "tcp"),
                    ),
                running = true,
            )
        val homeInfo =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 4L, ipAddr = 0x0A010008L, hostname = "raspberrypi", cost = 1L, nextHopPeerId = 4L),
                    ),
                peers = listOf(makePeer(peerId = 4L, proto = "wg")),
                running = true,
            )
        val uiState =
            projectStatusUiState(
                mapOf(
                    "office" to InstanceState.Running(officeInfo),
                    "home" to InstanceState.Running(homeInfo),
                ),
            )
        assertTrue(uiState.hasMultiplePeerTypes)
        assertEquals(4, uiState.peers.size)

        // Search by hostname (case-insensitive)
        assertEquals(listOf("MacBook-Pro"), filterPeers(uiState.peers, "macbook", PeerFilterType.ALL).map { it.hostname })
        // Search by virtual IP fragment
        assertEquals(listOf("nas-box"), filterPeers(uiState.peers, "10.0.0.3", PeerFilterType.ALL).map { it.hostname })
        // Search by network name
        assertEquals(listOf("raspberrypi"), filterPeers(uiState.peers, "HOME", PeerFilterType.ALL).map { it.hostname })
        // Search by protocol label
        assertEquals(listOf("raspberrypi"), filterPeers(uiState.peers, "WG", PeerFilterType.ALL).map { it.hostname })

        // Single-select filter chips
        assertEquals(
            setOf("MacBook-Pro", "Public-Relay", "raspberrypi"),
            filterPeers(uiState.peers, "", PeerFilterType.P2P).map { it.hostname }.toSet(),
        )
        assertEquals(
            listOf("nas-box"),
            filterPeers(uiState.peers, "", PeerFilterType.RELAY).map { it.hostname },
        )
        assertEquals(
            listOf("Public-Relay"),
            filterPeers(uiState.peers, "", PeerFilterType.PUBLIC_SERVER).map { it.hostname },
        )

        // Combined query + filter
        assertTrue(filterPeers(uiState.peers, "nas", PeerFilterType.P2P).isEmpty())
        assertEquals(listOf("nas-box"), filterPeers(uiState.peers, "nas", PeerFilterType.RELAY).map { it.hostname })

        // Single peer type returns hasMultiplePeerTypes = false
        val singleType = projectStatusUiState(mapOf("home" to InstanceState.Running(homeInfo)))
        assertFalse(singleType.hasMultiplePeerTypes)
    }

    @Test
    fun `TrafficRateTracker samples projected totals without traversing peers`() {
        fun singleSummary(
            rx: Long,
            tx: Long,
        ) = StatusTrafficSummary(
            rxTotal = rx,
            txTotal = tx,
            networkTrafficTotals = mapOf("mesh" to NetworkTrafficBytes(rxBytes = rx, txBytes = tx)),
        )
        var nowMs = 10_000L
        val tracker = TrafficRateTracker(clockMs = { nowMs })

        // First sample establishes baseline -> 0 B/s
        tracker.sample(singleSummary(rx = 1_000L, tx = 2_000L))
        assertEquals(listOf(0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L), tracker.txRateHistory.value)

        // Second sample computes 2-second delta rate from projected totals only
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 3_000L, tx = 5_000L))
        assertEquals(listOf(0L, 1_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_500L), tracker.txRateHistory.value)

        // Third sample verifies rolling 60-sample cap
        var rx = 3_000L
        var tx = 5_000L
        repeat(TrafficRateTracker.HISTORY_LEN) {
            nowMs += 2_000L
            rx += 200L
            tx += 400L
            tracker.sample(singleSummary(rx = rx, tx = tx))
        }
        assertEquals(TrafficRateTracker.HISTORY_LEN, tracker.rxRateHistory.value.size)
        assertEquals(TrafficRateTracker.HISTORY_LEN, tracker.txRateHistory.value.size)
        assertEquals(100L, tracker.rxRateHistory.value.last())
        assertEquals(200L, tracker.txRateHistory.value.last())
    }

    @Test
    fun `TrafficRateTracker clears history and resets baseline on service stop and empty running state`() {
        fun singleSummary(
            rx: Long,
            tx: Long,
        ) = StatusTrafficSummary(
            rxTotal = rx,
            txTotal = tx,
            networkTrafficTotals = mapOf("mesh" to NetworkTrafficBytes(rxBytes = rx, txBytes = tx)),
        )
        var nowMs = 1_000L
        val tracker = TrafficRateTracker(clockMs = { nowMs })

        tracker.sample(singleSummary(rx = 1_000L, tx = 500L))
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 3_000L, tx = 1_500L))
        assertEquals(listOf(0L, 1_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 500L), tracker.txRateHistory.value)

        // Explicit baseline reset (service stopped) clears history and saved snapshots
        tracker.resetBaseline()
        assertEquals(emptyList<Long>(), tracker.rxRateHistory.value)
        assertEquals(emptyList<Long>(), tracker.txRateHistory.value)

        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 9_000L, tx = 7_500L))
        assertEquals(listOf(0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L), tracker.txRateHistory.value)

        // Empty running state while all networks stop also clears history and snapshots
        nowMs += 2_000L
        tracker.sample(StatusTrafficSummary())
        assertEquals(emptyList<Long>(), tracker.rxRateHistory.value)
        assertEquals(emptyList<Long>(), tracker.txRateHistory.value)

        // Next running sample establishes a fresh baseline -> 0 B/s (no stale history or spike from 9_000L)
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 20_000L, tx = 15_000L))
        assertEquals(listOf(0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L), tracker.txRateHistory.value)

        // Following sample computes rate relative to the fresh baseline
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 24_000L, tx = 17_000L))
        assertEquals(listOf(0L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L), tracker.txRateHistory.value)
    }

    @Test
    fun `TrafficRateTracker clamps non-monotonic counter restarts to zero and resumes from new baseline`() {
        fun singleSummary(
            rx: Long,
            tx: Long,
        ) = StatusTrafficSummary(
            rxTotal = rx,
            txTotal = tx,
            networkTrafficTotals = mapOf("mesh" to NetworkTrafficBytes(rxBytes = rx, txBytes = tx)),
        )
        var nowMs = 5_000L
        val tracker = TrafficRateTracker(clockMs = { nowMs })

        tracker.sample(singleSummary(rx = 10_000L, tx = 8_000L))
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 14_000L, tx = 10_000L))
        assertEquals(listOf(0L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L), tracker.txRateHistory.value)

        // Counter drops after a running network restarts with the same name -> rate clamped to 0L
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 1_200L, tx = 600L))
        assertEquals(listOf(0L, 2_000L, 0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L, 0L), tracker.txRateHistory.value)

        // Next sample measures delta from the restarted counter
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 2_200L, tx = 1_000L))
        assertEquals(listOf(0L, 2_000L, 0L, 500L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L, 0L, 200L), tracker.txRateHistory.value)
    }

    @Test
    fun `TrafficRateTracker computes per-network toggle deltas and scales by actual elapsed time`() {
        var nowMs = 1_000L
        val tracker = TrafficRateTracker(clockMs = { nowMs })

        fun summaryOf(vararg networks: Pair<String, Pair<Long, Long>>): StatusTrafficSummary {
            val map =
                networks.associate { (name, bytes) ->
                    name to
                        InstanceState.Running(
                            NetworkInstanceRunningInfo(
                                peers = listOf(makePeer(peerId = 1L, rxBytes = bytes.first, txBytes = bytes.second)),
                                running = true,
                            ),
                        )
                }
            return projectStatusTrafficSummary(map)
        }

        // Tick 0: net-a baseline
        tracker.sample(summaryOf("net-a" to (1_000L to 500L)))
        assertEquals(listOf(0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L), tracker.txRateHistory.value)

        // Tick 1 (+2s): net-b starts with large counters; only net-a delta is counted (no spike from net-b)
        nowMs += 2_000L
        tracker.sample(summaryOf("net-a" to (3_000L to 1_500L), "net-b" to (500_000L to 250_000L)))
        assertEquals(listOf(0L, 1_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 500L), tracker.txRateHistory.value)

        // Tick 2 (+4s): both net-a (+4000/+2000) and net-b (+8000/+4000) divide by actual 4s elapsed
        nowMs += 4_000L
        tracker.sample(summaryOf("net-a" to (7_000L to 3_500L), "net-b" to (508_000L to 254_000L)))
        assertEquals(listOf(0L, 1_000L, 3_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 500L, 1_500L), tracker.txRateHistory.value)

        // Tick 3 (+2s): net-b stops; net-a continues cleanly without negative drop or spike
        nowMs += 2_000L
        tracker.sample(summaryOf("net-a" to (9_000L to 4_500L)))
        assertEquals(listOf(0L, 1_000L, 3_000L, 1_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 500L, 1_500L, 500L), tracker.txRateHistory.value)
    }

    @Test
    fun `TrafficRateTracker handles long resume gaps and rapid sub-second resumes safely`() {
        fun singleSummary(
            rx: Long,
            tx: Long,
        ) = StatusTrafficSummary(
            rxTotal = rx,
            txTotal = tx,
            networkTrafficTotals = mapOf("mesh" to NetworkTrafficBytes(rxBytes = rx, txBytes = tx)),
        )
        var nowMs = 1_000L
        val tracker = TrafficRateTracker(clockMs = { nowMs })

        // Baseline + normal 2s tick
        tracker.sample(singleSummary(rx = 1_000L, tx = 500L))
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 5_000L, tx = 2_500L))
        assertEquals(listOf(0L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L), tracker.txRateHistory.value)

        // Rapid lifecycle resume (0ms and 200ms < MIN_ELAPSED_MS) skips division without emitting spikes or 0 dips
        tracker.sample(singleSummary(rx = 5_500L, tx = 2_700L))
        nowMs += 200L
        tracker.sample(singleSummary(rx = 6_000L, tx = 3_000L))
        assertEquals(listOf(0L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L), tracker.txRateHistory.value)

        // Next normal tick (+2s from last recorded tick) computes accurate delta from preserved baseline
        nowMs += 1_800L
        tracker.sample(singleSummary(rx = 9_000L, tx = 4_500L))
        assertEquals(listOf(0L, 2_000L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L, 1_000L), tracker.txRateHistory.value)

        // Long background resume gap (30s > MAX_ELAPSED_MS) refreshes baseline and emits 0L (no accumulation spike)
        nowMs += 30_000L
        tracker.sample(singleSummary(rx = 10_009_000L, tx = 5_004_500L))
        assertEquals(listOf(0L, 2_000L, 2_000L, 0L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L, 1_000L, 0L), tracker.txRateHistory.value)

        // Next 2s tick measures rate relative to the refreshed post-resume baseline
        nowMs += 2_000L
        tracker.sample(singleSummary(rx = 10_013_000L, tx = 5_006_500L))
        assertEquals(listOf(0L, 2_000L, 2_000L, 0L, 2_000L), tracker.rxRateHistory.value)
        assertEquals(listOf(0L, 1_000L, 1_000L, 0L, 1_000L), tracker.txRateHistory.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `runStatusRatePolling resets baseline when stopped and ticks immediately on resume`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val owner =
                    object : LifecycleOwner {
                        val registry = LifecycleRegistry.createUnsafe(this)
                        override val lifecycle: Lifecycle get() = registry
                    }
                owner.registry.currentState = Lifecycle.State.RESUMED

                var resetCalls = 0
                var tickCalls = 0
                val stoppedJob =
                    launch {
                        runStatusRatePolling(
                            lifecycle = owner.lifecycle,
                            serviceRunning = false,
                            onResetBaseline = { resetCalls++ },
                            onTick = { tickCalls++ },
                        )
                    }
                runCurrent()
                assertTrue("Stopped polling coroutine must complete immediately", stoppedJob.isCompleted)
                assertEquals(1, resetCalls)
                assertEquals(0, tickCalls)

                // Advancing virtual time confirms zero scheduled 2000 ms wakeups
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(0, tickCalls)

                // When service is running and lifecycle is RESUMED, first tick fires immediately then every 2000 ms
                val runningJob =
                    launch {
                        runStatusRatePolling(
                            lifecycle = owner.lifecycle,
                            serviceRunning = true,
                            onResetBaseline = { resetCalls++ },
                            onTick = { tickCalls++ },
                        )
                    }
                runCurrent()
                assertEquals(1, tickCalls)
                advanceTimeBy(2_000L)
                runCurrent()
                assertEquals(2, tickCalls)
                advanceTimeBy(4_000L)
                runCurrent()
                assertEquals(4, tickCalls)

                // Dropping below RESUMED stops ticks
                owner.registry.currentState = Lifecycle.State.STARTED
                runCurrent()
                advanceTimeBy(6_000L)
                runCurrent()
                assertEquals(4, tickCalls)

                // Returning to RESUMED fires an immediate baseline/refresh tick
                owner.registry.currentState = Lifecycle.State.RESUMED
                runCurrent()
                assertEquals(5, tickCalls)

                runningJob.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `projectStatusUiState populates magicDnsZones only for enabled networks with default and custom zones`() {
        val info =
            NetworkInstanceRunningInfo(
                routes = listOf(makeRoute(peerId = 1L, hostname = "home-nas")),
                running = true,
            )
        val defaultZoneNet =
            SavedNetwork(
                id = "n1",
                config =
                    NetworkConfig(
                        networkName = "homelab",
                        enableMagicDns = true,
                    ),
            )
        val customZoneNet =
            SavedNetwork(
                id = "n2",
                config =
                    NetworkConfig(
                        networkName = "corp",
                        enableMagicDns = true,
                        tldDnsZone = "corp.internal.",
                    ),
            )
        val disabledNet =
            SavedNetwork(
                id = "n3",
                config =
                    NetworkConfig(
                        networkName = "guest",
                        enableMagicDns = false,
                        tldDnsZone = "guest.local",
                    ),
            )

        val projected =
            projectStatusUiState(
                states =
                    mapOf(
                        "homelab" to InstanceState.Running(info),
                        "corp" to InstanceState.Running(info),
                        "guest" to InstanceState.Running(info),
                        "unsaved" to InstanceState.Running(info),
                    ),
                savedNetworks = listOf(defaultZoneNet, customZoneNet, disabledNet),
            )

        assertEquals(
            mapOf(
                "homelab" to "homelab.et.net",
                "corp" to "corp.internal",
            ),
            projected.magicDnsZones,
        )
    }

    @Test
    fun `resolvePeerDetail builds magicDnsFqdn with zone deduplication and excludes ineligible peers`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, hostname = "home-nas"),
                        makeRoute(peerId = 2L, hostname = "trailing-dot."),
                        makeRoute(peerId = 3L, hostname = "already.homelab.et.net."),
                        makeRoute(peerId = 4L, hostname = "UPPER.HOMELAB.ET.NET"),
                        makeRoute(peerId = 5L, hostname = "   "),
                        makeRoute(peerId = 6L, hostname = "..."),
                        makeRoute(peerId = 7L, hostname = "public-relay", isPublicServer = true),
                        makeRoute(peerId = 8L, ipAddr = null, hostname = "no-ip-node"),
                    ),
                running = true,
            )
        val states = mapOf("homelab" to InstanceState.Running(info))

        val defaultSaved =
            SavedNetwork(
                id = "n1",
                config = NetworkConfig(networkName = "homelab", enableMagicDns = true),
            )
        val enabledState = projectStatusUiState(states, listOf(defaultSaved))

        assertEquals(
            "home-nas.homelab.et.net",
            resolvePeerDetailFromStates(states, "homelab", 1L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn,
        )
        assertEquals(
            "trailing-dot.homelab.et.net",
            resolvePeerDetailFromStates(states, "homelab", 2L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn,
        )
        assertEquals(
            "already.homelab.et.net",
            resolvePeerDetailFromStates(states, "homelab", 3L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn,
        )
        assertEquals(
            "UPPER.HOMELAB.ET.NET",
            resolvePeerDetailFromStates(states, "homelab", 4L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn,
        )
        assertNull(resolvePeerDetailFromStates(states, "homelab", 5L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn)
        assertNull(resolvePeerDetailFromStates(states, "homelab", 6L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn)
        assertNull(resolvePeerDetailFromStates(states, "homelab", 7L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn)
        assertNull(resolvePeerDetailFromStates(states, "homelab", 8L, listOf(defaultSaved), enabledState.magicDnsZones)?.magicDnsFqdn)

        // Custom tldDnsZone
        val customSaved =
            SavedNetwork(
                id = "n2",
                config =
                    NetworkConfig(
                        networkName = "homelab",
                        enableMagicDns = true,
                        tldDnsZone = "lan.example",
                    ),
            )
        val customState = projectStatusUiState(states, listOf(customSaved))
        assertEquals(
            "home-nas.lan.example",
            resolvePeerDetailFromStates(states, "homelab", 1L, listOf(customSaved), customState.magicDnsZones)?.magicDnsFqdn,
        )

        // Disabled MagicDNS returns null
        val disabledSaved =
            SavedNetwork(
                id = "n3",
                config = NetworkConfig(networkName = "homelab", enableMagicDns = false),
            )
        val disabledState = projectStatusUiState(states, listOf(disabledSaved))
        assertNull(resolvePeerDetailFromStates(states, "homelab", 1L, listOf(disabledSaved), disabledState.magicDnsZones)?.magicDnsFqdn)
    }

    @Test
    fun `projectStatusUiState maps UUID-keyed states to human-readable networkName across all sections`() {
        val netId = "550e8400-e29b-41d4-a716-446655440099"
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(
                            peerId = 1L,
                            ipAddr = 0x0A909005L,
                            hostname = "studio-gw",
                            proxyCidrs = listOf("0.0.0.0/0", "10.50.0.0/16"),
                        ),
                    ),
                peers = listOf(makePeer(peerId = 1L, latencyUs = 12_000L)),
                running = true,
            )
        val saved =
            SavedNetwork(
                id = netId,
                config =
                    NetworkConfig(
                        networkName = "Studio Mesh",
                        enableMagicDns = true,
                        exitNodes = listOf("10.144.144.5"),
                    ),
            )

        val states = mapOf(netId to InstanceState.Running(info))
        val projected =
            projectStatusUiState(
                states = states,
                savedNetworks = listOf(saved),
            )

        assertEquals(listOf("Studio Mesh"), projected.runningNetworks)
        assertEquals(1, projected.peers.size)
        assertEquals("Studio Mesh", projected.peers.single().network)
        assertEquals("Studio Mesh", projected.exitNodes.single().network)
        assertEquals(netId, projected.exitNodes.single().savedNetworkId)
        assertEquals("studio-gw", projected.exitNodes.single().activePeerHostname)
        assertEquals("Studio Mesh", projected.subnetRoutes.single().network)
        assertEquals(setOf("Studio Mesh"), projected.magicDnsZones.keys)
        assertEquals(
            "studio-gw.Studio-Mesh.et.net",
            resolvePeerDetailFromStates(states, "Studio Mesh", 1L, listOf(saved), projected.magicDnsZones)?.magicDnsFqdn,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `deriveSelectedPeerDetailFlow skips route traversal when selectedPeerKey is null during polling`() =
        runTest {
            val forbiddenRoutes =
                object : AbstractList<Route>() {
                    override val size: Int
                        get() = throw AssertionError("Must not allocate hostname map or read routes when selectedPeerKey is null")

                    override fun get(index: Int): Route =
                        throw AssertionError("Must not allocate hostname map or read routes when selectedPeerKey is null")
                }
            val statesFlow =
                MutableStateFlow<Map<String, InstanceState>>(
                    mapOf("mesh" to InstanceState.Running(NetworkInstanceRunningInfo(routes = forbiddenRoutes, running = true))),
                )
            val uiState = MutableStateFlow(StatusUiState(runningNetworks = listOf("mesh")))
            val selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val detailFlow =
                deriveSelectedPeerDetailFlow(
                    states = statesFlow,
                    uiState = uiState,
                    selectedPeerKey = selectedPeerKey,
                    scope = backgroundScope,
                    dispatcher = testDispatcher,
                )

            val job = backgroundScope.launch(testDispatcher) { detailFlow.collect {} }
            runCurrent()
            assertNull(detailFlow.value)
            assertEquals(0, statesFlow.subscriptionCount.value)

            // Emit another poll tick while selectedPeerKey stays null
            statesFlow.value =
                mapOf("mesh" to InstanceState.Running(NetworkInstanceRunningInfo(routes = forbiddenRoutes, running = true)))
            runCurrent()
            assertNull(detailFlow.value)
            assertNull(selectedPeerKey.value)
            assertEquals(0, statesFlow.subscriptionCount.value)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `deriveSelectedPeerDetailFlow clears selectedPeerKey on disconnect, restores pulse, and stays closed on reconnect`() =
        runTest {
            val infoWithBoth =
                NetworkInstanceRunningInfo(
                    routes =
                        listOf(
                            makeRoute(peerId = 1L, hostname = "gateway"),
                            makeRoute(peerId = 2L, hostname = "laptop", cost = 2L, nextHopPeerId = 1L),
                        ),
                    peers = listOf(makePeer(peerId = 1L)),
                    running = true,
                )
            val infoWithoutPeer2 =
                NetworkInstanceRunningInfo(
                    routes = listOf(makeRoute(peerId = 1L, hostname = "gateway")),
                    peers = listOf(makePeer(peerId = 1L)),
                    running = true,
                )

            val statesWithBoth = mapOf<String, InstanceState>("mesh" to InstanceState.Running(infoWithBoth))
            val statesWithoutPeer2 = mapOf<String, InstanceState>("mesh" to InstanceState.Running(infoWithoutPeer2))
            val stateWithBoth = projectStatusUiState(statesWithBoth)
            val stateWithoutPeer2 = projectStatusUiState(statesWithoutPeer2)

            val statesFlow = MutableStateFlow(statesWithBoth)
            val uiState = MutableStateFlow(stateWithBoth)
            val selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val detailFlow =
                deriveSelectedPeerDetailFlow(
                    states = statesFlow,
                    uiState = uiState,
                    selectedPeerKey = selectedPeerKey,
                    scope = backgroundScope,
                    dispatcher = testDispatcher,
                )

            val job = backgroundScope.launch(testDispatcher) { detailFlow.collect {} }
            runCurrent()
            assertNull(detailFlow.value)
            assertTrue(
                shouldEnableSharedPulse(
                    hasDirectPeer = uiState.value.hasDirectPeer,
                    isPeerDetailOpen = detailFlow.value != null,
                    showExitNodePicker = false,
                    showSubnetRoutesSheet = false,
                ),
            )

            // Select peer 2 -> detail resolves and SharedPulseProvider pauses
            selectedPeerKey.value = "mesh" to 2L
            runCurrent()
            assertNotNull(detailFlow.value)
            assertEquals(
                2L,
                detailFlow.value
                    ?.pair
                    ?.route
                    ?.peerId,
            )
            assertEquals("gateway", detailFlow.value?.nextHopHostname)
            assertFalse(
                shouldEnableSharedPulse(
                    hasDirectPeer = uiState.value.hasDirectPeer,
                    isPeerDetailOpen = detailFlow.value != null,
                    showExitNodePicker = false,
                    showSubnetRoutesSheet = false,
                ),
            )

            // Peer 2 drops offline -> detail becomes null, selectedPeerKey clears, pulse resumes
            statesFlow.value = statesWithoutPeer2
            uiState.value = stateWithoutPeer2
            runCurrent()
            assertNull(detailFlow.value)
            assertNull(selectedPeerKey.value)
            assertTrue(
                shouldEnableSharedPulse(
                    hasDirectPeer = uiState.value.hasDirectPeer,
                    isPeerDetailOpen = detailFlow.value != null,
                    showExitNodePicker = false,
                    showSubnetRoutesSheet = false,
                ),
            )

            // Peer 2 reconnects -> detail stays null and does not reopen
            statesFlow.value = statesWithBoth
            uiState.value = stateWithBoth
            runCurrent()
            assertNull(detailFlow.value)
            assertNull(selectedPeerKey.value)
            job.cancel()
        }

    @Test
    fun `localNodes and exitNodeSummaries stay structurally equal across poll ticks when only peer traffic or latency changes`() {
        val saved =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "mesh",
                        exitNodes = listOf("10.144.144.5"),
                    ),
            )

        fun buildTickState(
            latencyUs: Long,
            rxBytes: Long,
            txBytes: Long,
            localHostname: String = "self-phone",
            exitHostname: String = "exit-gw",
        ): Map<String, InstanceState> =
            mapOf(
                "mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo =
                                MyNodeInfo(
                                    virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                                    hostname = localHostname,
                                    version = "2.2.0",
                                    stunInfo =
                                        StunInfo(
                                            udpNatType = NatType.FullCone,
                                            publicIp = listOf("192.168.1.10", "203.0.113.5", "::1", "198.51.100.9"),
                                        ),
                                    listeners =
                                        listOf(
                                            UrlValue("ring://internal"),
                                            UrlValue("udp://0.0.0.0:11010"),
                                            UrlValue("tcp://0.0.0.0:11010"),
                                            UrlValue("tcp://[::]:11010"),
                                            UrlValue("wg://0.0.0.0:11011"),
                                        ),
                                    peerId = 42L,
                                ),
                            routes =
                                listOf(
                                    makeRoute(
                                        peerId = 5L,
                                        ipAddr = 0x0A909005L,
                                        hostname = exitHostname,
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                    makeRoute(peerId = 6L, ipAddr = 0x0A909006L, hostname = "peer-b"),
                                ),
                            peers =
                                listOf(
                                    makePeer(peerId = 5L, latencyUs = latencyUs, rxBytes = rxBytes, txBytes = txBytes),
                                    makePeer(peerId = 6L, latencyUs = latencyUs + 10_000L, rxBytes = rxBytes * 2, txBytes = txBytes * 2),
                                ),
                            running = true,
                        ),
                    ),
            )

        val tick1 = projectStatusUiState(buildTickState(latencyUs = 25_000L, rxBytes = 1_000L, txBytes = 500L), listOf(saved))
        val tick2 = projectStatusUiState(buildTickState(latencyUs = 145_000L, rxBytes = 999_000L, txBytes = 888_000L), listOf(saved))

        // exitNodes (with candidate latency badges) changed,
        // while projected localNodes and exitNodeSummaries remain structurally equal.
        assertNotEquals(tick1.exitNodes, tick2.exitNodes)
        assertEquals(tick1.localNodes, tick2.localNodes)
        assertEquals(tick1.exitNodeSummaries, tick2.exitNodeSummaries)

        // Verify exact local node projection formatting and order.
        val local = tick1.localNodes.items.single()
        assertEquals("mesh", local.network)
        assertEquals("10.144.144.1", local.virtualIpv4)
        assertEquals("self-phone", local.hostname)
        assertEquals(42L, local.peerId)
        assertEquals(NatType.FullCone, local.natType)
        assertEquals(listOf("203.0.113.5", "198.51.100.9"), local.publicIps)
        assertEquals("2.2.0", local.version)
        assertEquals(listOf("TCP+UDP 11010", "WG 11011"), local.listenerLabels)

        // Verify localNodes changes when a local field changes, while exitNodeSummaries stays equal.
        val tick3 =
            projectStatusUiState(
                buildTickState(latencyUs = 145_000L, rxBytes = 999_000L, txBytes = 888_000L, localHostname = "renamed-phone"),
                listOf(saved),
            )
        assertNotEquals(tick2.localNodes, tick3.localNodes)
        assertEquals(tick2.exitNodeSummaries, tick3.exitNodeSummaries)

        // Verify exitNodeSummaries changes when an exit summary field changes, while localNodes stays equal.
        val tick4 =
            projectStatusUiState(
                buildTickState(
                    latencyUs = 145_000L,
                    rxBytes = 999_000L,
                    txBytes = 888_000L,
                    localHostname = "renamed-phone",
                    exitHostname = "exit-gw-2",
                ),
                listOf(saved),
            )
        assertEquals(tick3.localNodes, tick4.localNodes)
        assertNotEquals(tick3.exitNodeSummaries, tick4.exitNodeSummaries)
    }

    @Test
    fun `localNodes handles null myNodeInfo, zero peerId, missing STUN info, and empty listeners`() {
        val states =
            mapOf(
                "net-a" to InstanceState.Running(NetworkInstanceRunningInfo(myNodeInfo = null, running = true)),
                "net-b" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo =
                                MyNodeInfo(
                                    virtualIpv4 = null,
                                    hostname = "node-b",
                                    version = "2.2.0",
                                    stunInfo = null,
                                    listeners = listOf(UrlValue("tun://et0")),
                                    peerId = 0L,
                                ),
                            running = true,
                        ),
                    ),
            )

        val projected = projectStatusUiState(states)
        assertEquals(2, projected.localNodes.items.size)

        val nodeA = projected.localNodes.items[0]
        assertEquals("net-a", nodeA.network)
        assertNull(nodeA.virtualIpv4)
        assertNull(nodeA.hostname)
        assertEquals(0L, nodeA.peerId)
        assertNull(nodeA.natType)
        assertTrue(nodeA.publicIps.isEmpty())
        assertNull(nodeA.version)
        assertTrue(nodeA.listenerLabels.isEmpty())

        val nodeB = projected.localNodes.items[1]
        assertEquals("net-b", nodeB.network)
        assertNull(nodeB.virtualIpv4)
        assertEquals("node-b", nodeB.hostname)
        assertEquals(0L, nodeB.peerId)
        assertNull(nodeB.natType)
        assertTrue(nodeB.publicIps.isEmpty())
        assertEquals("2.2.0", nodeB.version)
        assertTrue(nodeB.listenerLabels.isEmpty())
    }

    @Test
    fun `applyExitNodeSelection remembers lastUsedExitNode on select, preserves on clear, and captures legacy exit node`() =
        runBlocking {
            var stored =
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "mesh"),
                )
            val reloaded = mutableListOf<SavedNetwork>()

            // Selecting an exit node saves it into both exitNodes and lastUsedExitNode.
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = null),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.144.5",
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(listOf("10.144.144.5"), stored.config.exitNodes)
            assertEquals("10.144.144.5", stored.lastUsedExitNode)

            // Clearing (peerIp = null) clears exitNodes while keeping lastUsedExitNode intact.
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = "10.144.144.5"),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = null,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertNull(stored.config.exitNodes)
            assertEquals("10.144.144.5", stored.lastUsedExitNode)

            // Resuming with lastUsedExitNode restores exitNodes and reloads.
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = null),
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = stored.lastUsedExitNode,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(listOf("10.144.144.5"), stored.config.exitNodes)
            assertEquals("10.144.144.5", stored.lastUsedExitNode)
            assertEquals(3, reloaded.size)

            // Legacy saved network with exitNodes configured but lastUsedExitNode == null captures it on clear.
            var legacy =
                SavedNetwork(
                    id = "legacy-1",
                    config = NetworkConfig(networkName = "legacy", exitNodes = listOf("10.144.144.9")),
                    lastUsedExitNode = null,
                )
            assertEquals(
                ExitNodeMutationResult.Applied(previousExitNode = "10.144.144.9"),
                applyExitNodeSelection(
                    networkName = "legacy",
                    peerIp = null,
                    savedNetworkId = "legacy-1",
                    loadSavedNetworks = { listOf(legacy) },
                    saveNetwork = { legacy = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertNull(legacy.config.exitNodes)
            assertEquals("10.144.144.9", legacy.lastUsedExitNode)
        }

    @Test
    fun `projectStatusUiState projects lastUsedExitNode hostname for online peer, null for offline peer, and manualRoutesActive`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(
                            peerId = 5L,
                            ipAddr = 0x0A909005L, // 10.144.144.5
                            hostname = "tokyo-gw-01",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                peers = listOf(makePeer(peerId = 5L)),
                running = true,
            )
        val states = mapOf("id-1" to InstanceState.Running(info))

        // Online remembered peer -> resolves hostname
        val onlineRemembered =
            projectStatusUiState(
                states = states,
                savedNetworks =
                    listOf(
                        SavedNetwork(
                            id = "id-1",
                            config = NetworkConfig(networkName = "mesh", exitNodes = null),
                            lastUsedExitNode = "10.144.144.5",
                        ),
                    ),
            ).exitNodeSummaries.items.single()
        assertEquals(ExitNodeEffectiveStatus.NONE, onlineRemembered.status)
        assertEquals("10.144.144.5", onlineRemembered.lastUsedExitNode)
        assertEquals("tokyo-gw-01", onlineRemembered.lastUsedExitNodeHostname)
        assertFalse(onlineRemembered.manualRoutesActive)

        // Offline remembered peer -> keeps saved IP and leaves hostname null
        val offlineRemembered =
            projectStatusUiState(
                states = states,
                savedNetworks =
                    listOf(
                        SavedNetwork(
                            id = "id-1",
                            config = NetworkConfig(networkName = "mesh", exitNodes = null),
                            lastUsedExitNode = "10.144.144.99",
                        ),
                    ),
            ).exitNodeSummaries.items.single()
        assertEquals("10.144.144.99", offlineRemembered.lastUsedExitNode)
        assertNull(offlineRemembered.lastUsedExitNodeHostname)
        assertFalse(offlineRemembered.manualRoutesActive)

        // Manual routes active -> exposed on summary so UI hides toggle
        val manualRoutes =
            projectStatusUiState(
                states = states,
                savedNetworks =
                    listOf(
                        SavedNetwork(
                            id = "id-1",
                            config =
                                NetworkConfig(
                                    networkName = "mesh",
                                    exitNodes = listOf("10.144.144.5"),
                                    enableManualRoutes = true,
                                    routes = listOf("192.168.1.0/24"),
                                ),
                            lastUsedExitNode = "10.144.144.5",
                        ),
                    ),
            ).exitNodeSummaries.items.single()
        assertTrue(manualRoutes.manualRoutesActive)
        assertEquals(ExitNodeEffectiveStatus.OVERRIDDEN_BY_MANUAL_ROUTES, manualRoutes.status)
    }

    @Test
    fun `projectStatusUiState projects enableExitNode into exitNodes and exitNodeSummaries and preserves equality across poll ticks`() {
        val infoTick1 =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(hostname = "pixel-9", peerId = 1L),
                routes = listOf(makeRoute(peerId = 5L, ipAddr = 0x0A909005L, hostname = "mac-studio")),
                peers = listOf(makePeer(peerId = 5L, latencyUs = 12_000L, rxBytes = 1_000L, txBytes = 500L)),
                running = true,
            )
        val infoTick2 =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(hostname = "pixel-9", peerId = 1L),
                routes = listOf(makeRoute(peerId = 5L, ipAddr = 0x0A909005L, hostname = "mac-studio")),
                peers = listOf(makePeer(peerId = 5L, latencyUs = 88_000L, rxBytes = 99_000L, txBytes = 42_000L)),
                running = true,
            )
        val savedHosting =
            SavedNetwork(
                id = "net-home",
                config = NetworkConfig(networkName = "home-mesh", enableExitNode = true),
            )

        val ui1 = projectStatusUiState(mapOf("net-home" to InstanceState.Running(infoTick1)), listOf(savedHosting))
        val ui2 = projectStatusUiState(mapOf("net-home" to InstanceState.Running(infoTick2)), listOf(savedHosting))

        val group = ui1.exitNodes.single()
        val summary = ui1.exitNodeSummaries.items.single()
        assertEquals("net-home", group.savedNetworkId)
        assertTrue(group.isHostingExitNode)
        assertEquals("net-home", summary.savedNetworkId)
        assertTrue(summary.isHostingExitNode)
        assertEquals(ExitNodeEffectiveStatus.NONE, summary.status)

        // Peer-only latency/traffic poll ticks must keep ExitNodeSummaryListUiModel structurally equal.
        assertEquals(ui1.exitNodeSummaries, ui2.exitNodeSummaries)

        // Default StatusUiState(exitNodes = ...) projection forwards savedNetworkId and isHostingExitNode.
        val derivedSummary = StatusUiState(exitNodes = ui1.exitNodes).exitNodeSummaries.items.single()
        assertEquals("net-home", derivedSummary.savedNetworkId)
        assertTrue(derivedSummary.isHostingExitNode)
    }

    @Test
    fun `applyRunAsExitNode persists and reloads, skips no-ops, blocks enable with remote exit node, and always allows stop`() =
        runBlocking {
            var stored =
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "mesh", enableExitNode = false),
                )
            val reloaded = mutableListOf<SavedNetwork>()

            // Enable hosting -> persists true and reloads
            assertEquals(
                ExitNodeMutationResult.Applied(),
                applyRunAsExitNode(
                    networkName = "mesh",
                    enable = true,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(true, stored.config.enableExitNode)
            assertEquals(1, reloaded.size)

            // No-op when already enabled -> returns NoOp without saving or reloading
            assertEquals(
                ExitNodeMutationResult.NoOp,
                applyRunAsExitNode(
                    networkName = "mesh",
                    enable = true,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(1, reloaded.size)

            // Disable hosting -> persists false and reloads
            assertEquals(
                ExitNodeMutationResult.Applied(),
                applyRunAsExitNode(
                    networkName = "mesh",
                    enable = false,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(false, stored.config.enableExitNode)
            assertEquals(2, reloaded.size)

            // Reload failure surfaces ReloadFailed instead of Applied
            assertEquals(
                ExitNodeMutationResult.ReloadFailed("hosting reload failed"),
                applyRunAsExitNode(
                    networkName = "mesh",
                    enable = true,
                    savedNetworkId = "net-1",
                    loadSavedNetworks = { listOf(stored) },
                    saveNetwork = { stored = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.failure(IllegalStateException("hosting reload failed"))
                    },
                ),
            )
            assertEquals(3, reloaded.size)

            // Enabling while a remote exit node is configured -> rejected
            var withRemote =
                SavedNetwork(
                    id = "net-2",
                    config = NetworkConfig(networkName = "remote-mesh", exitNodes = listOf("10.144.0.5"), enableExitNode = false),
                )
            assertEquals(
                ExitNodeMutationResult.BlockedByRemoteExitNode,
                applyRunAsExitNode(
                    networkName = "remote-mesh",
                    enable = true,
                    savedNetworkId = "net-2",
                    loadSavedNetworks = { listOf(withRemote) },
                    saveNetwork = { withRemote = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(false, withRemote.config.enableExitNode)
            assertEquals(3, reloaded.size)

            // Stopping hosting when BOTH enableExitNode and remote exitNodes were set in editor -> allowed
            var bothEnabled =
                SavedNetwork(
                    id = "net-3",
                    config = NetworkConfig(networkName = "both-mesh", exitNodes = listOf("10.144.0.5"), enableExitNode = true),
                )
            assertEquals(
                ExitNodeMutationResult.Applied(),
                applyRunAsExitNode(
                    networkName = "both-mesh",
                    enable = false,
                    savedNetworkId = "net-3",
                    loadSavedNetworks = { listOf(bothEnabled) },
                    saveNetwork = { bothEnabled = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertEquals(false, bothEnabled.config.enableExitNode)
            assertEquals(listOf("10.144.0.5"), bothEnabled.config.exitNodes)
            assertEquals(4, reloaded.size)
        }

    @Test
    fun `applyExitNodeSelection blocks remote while hosting, allows null clear, and resolves savedNetworkId`() =
        runBlocking {
            val reloaded = mutableListOf<SavedNetwork>()

            // 1. Selecting a remote exit node while local hosting is enabled -> rejected
            var hostingNet =
                SavedNetwork(
                    id = "host-1",
                    config = NetworkConfig(networkName = "mesh", enableExitNode = true, exitNodes = null),
                )
            assertEquals(
                ExitNodeMutationResult.BlockedByHostingExitNode,
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "10.144.0.5",
                    savedNetworkId = "host-1",
                    loadSavedNetworks = { listOf(hostingNet) },
                    saveNetwork = { hostingNet = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ),
            )
            assertNull(hostingNet.config.exitNodes)
            assertTrue(reloaded.isEmpty())

            // 2. Clearing a legacy dual-exit config (peerIp == null while enableExitNode == true) -> allowed
            var legacyDual =
                SavedNetwork(
                    id = "dual-1",
                    config =
                        NetworkConfig(
                            networkName = "legacy-mesh",
                            enableExitNode = true,
                            exitNodes = listOf("10.144.0.5"),
                        ),
                )
            assertTrue(
                applyExitNodeSelection(
                    networkName = "legacy-mesh",
                    peerIp = null,
                    savedNetworkId = "dual-1",
                    loadSavedNetworks = { listOf(legacyDual) },
                    saveNetwork = { legacyDual = it },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ) is ExitNodeMutationResult.Applied,
            )
            assertNull(legacyDual.config.exitNodes)
            assertEquals(true, legacyDual.config.enableExitNode)
            assertEquals("10.144.0.5", legacyDual.lastUsedExitNode)
            assertEquals(1, reloaded.size)

            // 3. Duplicate network names resolve strictly by savedNetworkId
            var firstSameName =
                SavedNetwork(
                    id = "dup-1",
                    config = NetworkConfig(networkName = "shared-mesh", exitNodes = null),
                )
            var secondSameName =
                SavedNetwork(
                    id = "dup-2",
                    config = NetworkConfig(networkName = "shared-mesh", exitNodes = null),
                )
            assertTrue(
                applyExitNodeSelection(
                    networkName = "shared-mesh",
                    peerIp = "10.144.0.9",
                    savedNetworkId = "dup-2",
                    loadSavedNetworks = { listOf(firstSameName, secondSameName) },
                    saveNetwork = { updated ->
                        when (updated.id) {
                            "dup-1" -> firstSameName = updated
                            "dup-2" -> secondSameName = updated
                        }
                    },
                    reloadNetwork = {
                        reloaded.add(it)
                        Result.success(Unit)
                    },
                ) is ExitNodeMutationResult.Applied,
            )
            assertNull(firstSameName.config.exitNodes)
            assertEquals(listOf("10.144.0.9"), secondSameName.config.exitNodes)
            assertEquals("dup-2", reloaded.last().id)
        }

    @Test
    fun `peerPinKey derives stable network-scoped keys from hostname or IPv4 and returns null when both are missing`() {
        assertEquals("mesh|host|home-nas", peerPinKey("mesh", "  Home-NAS  ", "10.126.126.2"))
        assertEquals("mesh|ip|10.126.126.2", peerPinKey("mesh", "   ", "10.126.126.2"))
        assertNull(peerPinKey("mesh", "", null))
        assertNull(peerPinKey("mesh", "   ", "0.0.0.0"))
        assertNull(peerPinKey("   ", "home-nas", "10.126.126.2"))
        assertNotEquals(
            peerPinKey("net-a", "nas", "10.0.0.2"),
            peerPinKey("net-b", "nas", "10.0.0.2"),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `projectStatusUiStateFlow combines pinnedPeers, survives peerId restart changes, and preserves filters`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val nasKey = peerPinKey("mesh", "home-nas", "10.126.126.2")!!
            val offlineKey = peerPinKey("mesh", "offline-node", "10.126.126.99")!!

            val infoBeforeRestart =
                NetworkInstanceRunningInfo(
                    routes =
                        listOf(
                            makeRoute(peerId = 101L, ipAddr = 0x0A7E7E02L, hostname = "Home-NAS", cost = 1L),
                            makeRoute(peerId = 102L, ipAddr = 0x0A7E7E09L, hostname = "office-pi", cost = 2L, nextHopPeerId = 101L),
                            makeRoute(peerId = 103L, ipAddr = null, hostname = "", cost = 2L, nextHopPeerId = 101L),
                        ),
                    peers = listOf(makePeer(peerId = 101L, latencyUs = 12_000L)),
                    running = true,
                )
            val statesFlow = MutableStateFlow<Map<String, InstanceState>>(mapOf("mesh" to InstanceState.Running(infoBeforeRestart)))
            val pinnedFlow = MutableStateFlow(setOf(nasKey, offlineKey))
            val searchFlow = MutableStateFlow("")
            val filterFlow = MutableStateFlow(PeerFilterType.ALL)

            val baseFlow =
                projectStatusUiStateFlow(
                    states = statesFlow,
                    pinnedPeers = pinnedFlow,
                    scope = backgroundScope,
                    dispatcher = dispatcher,
                )
            val filteredFlow =
                filterStatusUiStateFlow(
                    baseState = baseFlow,
                    searchQuery = searchFlow,
                    filterType = filterFlow,
                    scope = backgroundScope,
                    dispatcher = dispatcher,
                )
            val collectJob = launch(dispatcher) { filteredFlow.collect {} }
            runCurrent()

            val initial = filteredFlow.value
            assertEquals(3, initial.peers.size)
            val nasRow = initial.peers.first { it.hostname == "Home-NAS" }
            val officeRow = initial.peers.first { it.hostname == "office-pi" }
            val anonymousRow = initial.peers.first { it.peerId == 103L }
            assertTrue(nasRow.isPinned)
            assertEquals(nasKey, nasRow.pinKey)
            assertFalse(officeRow.isPinned)
            assertNull(anonymousRow.pinKey)
            assertFalse(anonymousRow.isPinned)
            assertTrue(offlineKey in initial.pinnedPeers)

            // Search and filter preserve pin flags.
            filterFlow.value = PeerFilterType.P2P
            runCurrent()
            assertEquals(listOf("Home-NAS"), filteredFlow.value.filteredPeers.map { it.hostname })
            assertTrue(
                filteredFlow.value.filteredPeers
                    .single()
                    .isPinned,
            )

            filterFlow.value = PeerFilterType.RELAY
            runCurrent()
            assertEquals(listOf("office-pi", "peer-103"), filteredFlow.value.filteredPeers.map { it.hostname })
            assertTrue(filteredFlow.value.filteredPeers.none { it.isPinned })

            filterFlow.value = PeerFilterType.ALL
            searchFlow.value = "home"
            runCurrent()
            assertEquals(listOf("Home-NAS"), filteredFlow.value.filteredPeers.map { it.hostname })
            assertTrue(
                filteredFlow.value.filteredPeers
                    .single()
                    .isPinned,
            )

            // Simulate restart where peerId changes from 101L to 999L and offline-node reconnects.
            searchFlow.value = ""
            val infoAfterRestart =
                NetworkInstanceRunningInfo(
                    routes =
                        listOf(
                            makeRoute(peerId = 999L, ipAddr = 0x0A7E7E02L, hostname = "home-nas", cost = 1L),
                            makeRoute(peerId = 888L, ipAddr = 0x0A7E7E63L, hostname = "offline-node", cost = 1L),
                        ),
                    peers = listOf(makePeer(peerId = 999L), makePeer(peerId = 888L)),
                    running = true,
                )
            val afterRestartStates = mapOf<String, InstanceState>("mesh" to InstanceState.Running(infoAfterRestart))
            statesFlow.value = afterRestartStates
            runCurrent()

            assertTrue(filteredFlow.value.peers.all { it.isPinned })
            val detail =
                resolvePeerDetailFromStates(
                    afterRestartStates,
                    "mesh",
                    999L,
                    pinnedPeers = filteredFlow.value.pinnedPeers,
                )
            assertNotNull(detail)
            assertEquals(nasKey, detail!!.pinKey)
            assertTrue(detail.isPinned)

            collectJob.cancel()
        }

    @Test
    fun `projectStatusUiState and resolvePeerDetail key pins by SavedNetwork id, survive rename, and match legacy keys`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 101L, ipAddr = 0x0A7E7E02L, hostname = "Home-NAS", cost = 1L),
                        makeRoute(peerId = 102L, ipAddr = 0x0A7E7E09L, hostname = "", cost = 1L),
                    ),
                peers = listOf(makePeer(peerId = 101L), makePeer(peerId = 102L)),
                running = true,
            )
        val savedHome =
            SavedNetwork(
                id = "net-uuid-1",
                config = NetworkConfig(networkName = "Home"),
            )
        val states = mapOf("net-uuid-1" to InstanceState.Running(info))

        val canonicalHostKey = peerPinKey("net-uuid-1", "Home-NAS", "10.126.126.2")!!
        val legacyHostKey = peerPinKey("Home", "Home-NAS", "10.126.126.2")!!
        val canonicalIpKey = peerPinKey("net-uuid-1", "", "10.126.126.9")!!
        val legacyIpKey = peerPinKey("Home", "", "10.126.126.9")!!

        // Pre-upgrade legacy display-name keys still match as pinned in both row and detail models.
        val withLegacyPins =
            projectStatusUiState(
                states = states,
                savedNetworks = listOf(savedHome),
                pinnedPeers = setOf(legacyHostKey, legacyIpKey),
            )
        val legacyHostRow = withLegacyPins.peers.first { it.peerId == 101L }
        val legacyIpRow = withLegacyPins.peers.first { it.peerId == 102L }
        assertEquals(canonicalHostKey, legacyHostRow.pinKey)
        assertEquals(legacyHostKey, legacyHostRow.legacyPinKey)
        assertTrue(legacyHostRow.isPinned)
        assertEquals(canonicalIpKey, legacyIpRow.pinKey)
        assertEquals(legacyIpKey, legacyIpRow.legacyPinKey)
        assertTrue(legacyIpRow.isPinned)

        val legacyDetail =
            resolvePeerDetailFromStates(
                states = states,
                network = "Home",
                peerId = 101L,
                savedNetworks = listOf(savedHome),
                pinnedPeers = withLegacyPins.pinnedPeers,
                networkPinScopes = withLegacyPins.networkPinScopes,
            )
        assertNotNull(legacyDetail)
        assertEquals(canonicalHostKey, legacyDetail!!.pinKey)
        assertEquals(legacyHostKey, legacyDetail.legacyPinKey)
        assertTrue(legacyDetail.isPinned)

        // Canonical stable-ID pin survives renaming the saved network from "Home" to "Studio".
        val renamedNetwork = savedHome.copy(config = savedHome.config.copy(networkName = "Studio"))
        val afterRename =
            projectStatusUiState(
                states = states,
                savedNetworks = listOf(renamedNetwork),
                pinnedPeers = setOf(canonicalHostKey),
            )
        val renamedRow = afterRename.peers.first { it.peerId == 101L }
        assertEquals("Studio", renamedRow.network)
        assertEquals(canonicalHostKey, renamedRow.pinKey)
        assertTrue(renamedRow.isPinned)

        val renamedDetail =
            resolvePeerDetailFromStates(
                states = states,
                network = "Studio",
                peerId = 101L,
                savedNetworks = listOf(renamedNetwork),
                pinnedPeers = afterRename.pinnedPeers,
                networkPinScopes = afterRename.networkPinScopes,
            )
        assertNotNull(renamedDetail)
        assertEquals(canonicalHostKey, renamedDetail!!.pinKey)
        assertTrue(renamedDetail.isPinned)
    }

    @Test
    fun `applyExitNodeSelection and applyToggleExcludedSubnet skip loadSavedNetworks on invalid input`() =
        runBlocking {
            var loadCalls = 0
            val failingLoader: suspend () -> List<SavedNetwork> = {
                loadCalls += 1
                emptyList()
            }

            assertEquals(
                ExitNodeMutationResult.InvalidAddress,
                applyExitNodeSelection(
                    networkName = "mesh",
                    peerIp = "not-an-ip",
                    loadSavedNetworks = failingLoader,
                    saveNetwork = {},
                    reloadNetwork = { Result.success(Unit) },
                ),
            )
            assertFalse(
                applyToggleExcludedSubnet(
                    networkName = "mesh",
                    cidr = "not-a-cidr",
                    included = false,
                    loadSavedNetworks = failingLoader,
                    saveNetwork = {},
                    updateSubnetRouting = {},
                ),
            )
            assertFalse(
                applyToggleExcludedSubnet(
                    networkName = "mesh",
                    cidr = "0.0.0.0/0",
                    included = false,
                    loadSavedNetworks = failingLoader,
                    saveNetwork = {},
                    updateSubnetRouting = {},
                ),
            )
            assertEquals(0, loadCalls)
        }

    @Test
    fun `executeSubnetMutation maps non-cancellation exceptions to false and rethrows CancellationException`() =
        runBlocking {
            assertTrue(executeSubnetMutation { true })
            assertFalse(executeSubnetMutation { false })
            assertFalse(executeSubnetMutation { throw IllegalStateException("disk full") })

            var caughtCancellation = false
            try {
                executeSubnetMutation { throw CancellationException("cancelled") }
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue(caughtCancellation)
        }

    @Test
    fun `findSubnetRouteGroup matches savedNetworkId strictly and falls back to networkName only when null`() {
        val groupA =
            NetworkSubnetRoutesUiModel(
                network = "shared-mesh",
                savedNetworkId = "id-a",
                acceptPeerSubnets = true,
                manualRoutesActive = false,
                routes = emptyList(),
            )
        val groupB =
            NetworkSubnetRoutesUiModel(
                network = "shared-mesh",
                savedNetworkId = "id-b",
                acceptPeerSubnets = false,
                manualRoutesActive = true,
                routes = emptyList(),
            )
        val groups = listOf(groupA, groupB)

        assertEquals(groupB, findSubnetRouteGroup(groups, savedNetworkId = "id-b", networkName = "shared-mesh"))
        assertNull(findSubnetRouteGroup(groups, savedNetworkId = "missing-id", networkName = "shared-mesh"))
        assertEquals(groupA, findSubnetRouteGroup(groups, savedNetworkId = null, networkName = "shared-mesh"))
        assertNull(findSubnetRouteGroup(groups, savedNetworkId = null, networkName = "other-mesh"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `steady-state byte-counter and latency ticks invoke projectStatusUiState zero times via topologyStates`() =
        runTest {
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.Default)
            try {
                engine.setForeground(true)
                engine.setLiveTelemetryActive(true)
                val saved = SavedNetwork(id = "mesh-id", config = NetworkConfig(networkName = "mesh"))
                runBlocking {
                    assertTrue(engine.start(saved, "instance_name = \"mesh-id\"").isSuccess)
                }

                fun makeInfo(
                    rxBytes: Long,
                    txBytes: Long,
                    latencyUs: Long,
                    natType: NatType = NatType.Unknown,
                    publicIps: List<String> = emptyList(),
                ): NetworkInstanceRunningInfo =
                    NetworkInstanceRunningInfo(
                        myNodeInfo =
                            MyNodeInfo(
                                virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                                hostname = "self",
                                peerId = 100L,
                                stunInfo = StunInfo(udpNatType = natType, publicIp = publicIps),
                            ),
                        routes = listOf(makeRoute(peerId = 1L, hostname = "peer-1", proxyCidrs = listOf("0.0.0.0/0", "10.50.0.0/16"))),
                        peers = listOf(makePeer(peerId = 1L, latencyUs = latencyUs, rxBytes = rxBytes, txBytes = txBytes)),
                        running = true,
                    )

                // Initial topology load
                engine.applyPolledInfos(mapOf("mesh-id" to makeInfo(rxBytes = 1_000L, txBytes = 500L, latencyUs = 20_000L)), 1_000L)

                val projectionCount = AtomicInteger(0)
                val testDispatcher = StandardTestDispatcher(testScheduler)
                val savedFlow = MutableStateFlow(listOf(saved))
                val uiStateFlow =
                    projectStatusUiStateFlow(
                        states = engine.topologyStates,
                        savedNetworks = savedFlow,
                        scope = backgroundScope,
                        dispatcher = testDispatcher,
                        projector = { stateMap, networks, pinned ->
                            projectionCount.incrementAndGet()
                            projectStatusUiState(stateMap, networks, pinned)
                        },
                    )
                val trafficFlow =
                    projectStatusTrafficSummaryFlow(
                        states = engine.states,
                        scope = backgroundScope,
                        dispatcher = testDispatcher,
                    )
                val peerMetricsFlow =
                    projectPeerLiveMetricsFlow(
                        states = engine.states,
                        savedNetworks = savedFlow,
                        scope = backgroundScope,
                        dispatcher = testDispatcher,
                    )
                val localNodesFlow =
                    projectLocalNodesFlow(
                        states = engine.states,
                        savedNetworks = savedFlow,
                        scope = backgroundScope,
                        dispatcher = testDispatcher,
                    )

                val jobs =
                    listOf(
                        backgroundScope.launch(testDispatcher) { uiStateFlow.collect {} },
                        backgroundScope.launch(testDispatcher) { trafficFlow.collect {} },
                        backgroundScope.launch(testDispatcher) { peerMetricsFlow.collect {} },
                        backgroundScope.launch(testDispatcher) { localNodesFlow.collect {} },
                    )
                runCurrent()

                assertTrue(projectionCount.get() >= 1)
                assertEquals(1, uiStateFlow.value.peers.size)
                assertEquals(1_000L, trafficFlow.value.rxTotal)
                assertEquals(20L, peerMetricsFlow.value["mesh-1"]?.latencyBadge?.latencyMs)
                assertEquals(
                    NatType.Unknown,
                    localNodesFlow.value.items
                        .single()
                        .natType,
                )

                // Steady-state 2-second byte-counter, latency, and STUN settlement ticks with identical topology.
                projectionCount.set(0)
                for (tick in 1..5) {
                    engine.applyPolledInfos(
                        mapOf(
                            "mesh-id" to
                                makeInfo(
                                    rxBytes = 1_000L + tick * 50_000L,
                                    txBytes = 500L + tick * 25_000L,
                                    latencyUs = (20L + tick * 15L) * 1_000L,
                                    natType = if (tick >= 3) NatType.FullCone else NatType.Unknown,
                                    publicIps = if (tick >= 3) listOf("203.0.113.42") else emptyList(),
                                ),
                        ),
                        nowElapsed = 1_000L + tick * 2_000L,
                    )
                    runCurrent()
                }

                // Zero topology re-projections occurred during all 5 steady-state telemetry ticks.
                assertEquals(
                    "projectStatusUiState must run zero times during steady-state byte-counter/latency/STUN ticks",
                    0,
                    projectionCount.get(),
                )
                // Lightweight telemetry flows stayed live and up to date.
                assertEquals(251_000L, trafficFlow.value.rxTotal)
                assertEquals(125_500L, trafficFlow.value.txTotal)
                assertEquals(95L, peerMetricsFlow.value["mesh-1"]?.latencyBadge?.latencyMs)
                assertEquals(
                    NatType.FullCone,
                    localNodesFlow.value.items
                        .single()
                        .natType,
                )
                assertEquals(
                    listOf("203.0.113.42"),
                    localNodesFlow.value.items
                        .single()
                        .publicIps,
                )

                jobs.forEach { it.cancel() }
            } finally {
                engine.shutdown()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `deriveSelectedPeerDetailFlow streams live telemetry while open and unsubscribes on dismiss`() =
        runTest {
            fun makeState(
                rxBytes: Long,
                txBytes: Long,
                latencyUs: Long,
            ): Map<String, InstanceState> =
                mapOf(
                    "mesh" to
                        InstanceState.Running(
                            NetworkInstanceRunningInfo(
                                routes = listOf(makeRoute(peerId = 1L, hostname = "gateway")),
                                peers = listOf(makePeer(peerId = 1L, latencyUs = latencyUs, rxBytes = rxBytes, txBytes = txBytes)),
                                running = true,
                            ),
                        ),
                )

            val statesFlow = MutableStateFlow(makeState(rxBytes = 1_000L, txBytes = 500L, latencyUs = 20_000L))
            val uiStateFlow = MutableStateFlow(projectStatusUiState(statesFlow.value))
            val selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val detailFlow =
                deriveSelectedPeerDetailFlow(
                    states = statesFlow,
                    uiState = uiStateFlow,
                    selectedPeerKey = selectedPeerKey,
                    scope = backgroundScope,
                    dispatcher = testDispatcher,
                )

            val job = backgroundScope.launch(testDispatcher) { detailFlow.collect {} }
            runCurrent()

            // Closed: raw states flow is not subscribed.
            assertNull(detailFlow.value)
            assertEquals(0, statesFlow.subscriptionCount.value)

            // Open dialog: subscribes to raw states and streams live byte counters & latency.
            selectedPeerKey.value = "mesh" to 1L
            runCurrent()
            assertEquals(1, statesFlow.subscriptionCount.value)
            assertEquals(
                1_000L,
                detailFlow.value
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.rxBytesLong,
            )
            assertEquals(
                20L,
                detailFlow.value
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.latencyMs,
            )

            // Live tick while open (uiState unchanged): PeerDetailData updates immediately.
            statesFlow.value = makeState(rxBytes = 98_765L, txBytes = 43_210L, latencyUs = 85_000L)
            runCurrent()
            assertEquals(
                98_765L,
                detailFlow.value
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.rxBytesLong,
            )
            assertEquals(
                43_210L,
                detailFlow.value
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.txBytesLong,
            )
            assertEquals(
                85L,
                detailFlow.value
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.latencyMs,
            )

            // Dismiss dialog: immediately unsubscribes from raw states.
            selectedPeerKey.value = null
            runCurrent()
            assertNull(detailFlow.value)
            assertEquals(0, statesFlow.subscriptionCount.value)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `filterStatusUiStateFlow precomputes pinnedPeerRows and unpinnedPeerRows`() =
        runTest {
            val info =
                NetworkInstanceRunningInfo(
                    routes =
                        listOf(
                            makeRoute(peerId = 1L, hostname = "alpha-nas", cost = 1L),
                            makeRoute(peerId = 2L, hostname = "beta-relay", cost = 2L, nextHopPeerId = 1L),
                            makeRoute(peerId = 3L, hostname = "alpha-laptop", cost = 1L),
                        ),
                    peers = listOf(makePeer(peerId = 1L), makePeer(peerId = 3L)),
                    running = true,
                )
            val nasKey = peerPinKey("mesh", "alpha-nas", "10.144.144.1")!!
            val baseState =
                MutableStateFlow(
                    projectStatusUiState(
                        states = mapOf("mesh" to InstanceState.Running(info)),
                        pinnedPeers = setOf(nasKey),
                    ),
                )
            val searchQuery = MutableStateFlow("")
            val filterType = MutableStateFlow(PeerFilterType.ALL)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val filtered =
                filterStatusUiStateFlow(
                    baseState = baseState,
                    searchQuery = searchQuery,
                    filterType = filterType,
                    scope = backgroundScope,
                    dispatcher = testDispatcher,
                )

            val job = backgroundScope.launch(testDispatcher) { filtered.collect {} }
            runCurrent()
            assertEquals(listOf("alpha-nas"), filtered.value.pinnedPeerRows.map { it.hostname })
            assertEquals(
                listOf("alpha-laptop", "beta-relay"),
                filtered.value.unpinnedPeerRows
                    .map { it.hostname }
                    .sorted(),
            )

            searchQuery.value = "alpha"
            runCurrent()
            assertEquals(listOf("alpha-nas"), filtered.value.pinnedPeerRows.map { it.hostname })
            assertEquals(listOf("alpha-laptop"), filtered.value.unpinnedPeerRows.map { it.hostname })

            filterType.value = PeerFilterType.RELAY
            searchQuery.value = ""
            runCurrent()
            assertTrue(filtered.value.pinnedPeerRows.isEmpty())
            assertEquals(listOf("beta-relay"), filtered.value.unpinnedPeerRows.map { it.hostname })
            job.cancel()
        }

    @Test
    fun `benchmark 200-peer steady-state ticks eliminates CIDR and topology projection cost per tick`() {
        val peerCount = 200
        val saved =
            listOf(
                SavedNetwork(
                    id = "bench-mesh",
                    config =
                        NetworkConfig(
                            networkName = "bench-mesh",
                            exitNodes = listOf("10.144.0.1"),
                            excludedPeerSubnets = listOf("192.168.100.0/24", "172.16.0.0/16"),
                        ),
                ),
            )

        fun build200PeerTick(tick: Int): Map<String, InstanceState> {
            val routes =
                List(peerCount) { idx ->
                    val peerId = (idx + 1).toLong()
                    makeRoute(
                        peerId = peerId,
                        ipAddr = 0x0A900000L + peerId,
                        hostname = "peer-${idx.toString().padStart(3, '0')}",
                        proxyCidrs =
                            when {
                                idx % 10 == 0 -> listOf("0.0.0.0/0", "10.${idx % 200}.0.0/24", "192.168.${idx % 200}.0/24")
                                idx % 3 == 0 -> listOf("10.${idx % 200}.1.0/24", "172.20.${idx % 200}.0/24")
                                else -> emptyList()
                            },
                    )
                }
            val peers =
                List(peerCount) { idx ->
                    val peerId = (idx + 1).toLong()
                    makePeer(
                        peerId = peerId,
                        latencyUs = (20L + ((idx + tick) % 30)) * 1_000L,
                        rxBytes = 10_000L * (tick + 1) + idx,
                        txBytes = 5_000L * (tick + 1) + idx,
                    )
                }
            return mapOf(
                "bench-mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo =
                                MyNodeInfo(
                                    virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                                    hostname = "local-node",
                                    peerId = 9999L,
                                ),
                            routes = routes,
                            peers = peers,
                            running = true,
                        ),
                    ),
            )
        }

        val ticks = List(20) { build200PeerTick(it) }

        // Warmup
        repeat(5) { i ->
            projectStatusUiState(ticks[i % ticks.size], saved)
            projectStatusTrafficSummary(ticks[i % ticks.size])
            projectPeerLiveMetrics(ticks[i % ticks.size], saved)
            projectLocalNodesFromStates(ticks[i % ticks.size], saved)
        }

        val iterations = 100
        val beforeStartNs = System.nanoTime()
        var beforeChecksum = 0L
        repeat(iterations) { i ->
            val state = projectStatusUiState(ticks[i % ticks.size], saved)
            beforeChecksum += state.peers.size + state.subnetRoutes.size
        }
        val beforeTotalNs = System.nanoTime() - beforeStartNs

        val afterStartNs = System.nanoTime()
        var afterChecksum = 0L
        repeat(iterations) { i ->
            val tick = ticks[i % ticks.size]
            val traffic = projectStatusTrafficSummary(tick)
            val metrics = projectPeerLiveMetrics(tick, saved)
            val local = projectLocalNodesFromStates(tick, saved)
            afterChecksum += traffic.rxTotal + metrics.size + local.items.size
        }
        val afterTotalNs = System.nanoTime() - afterStartNs

        assertTrue(beforeChecksum > 0L)
        assertTrue(afterChecksum > 0L)
        val beforePerTickUs = beforeTotalNs / iterations / 1_000.0
        val afterPerTickUs = afterTotalNs / iterations / 1_000.0
        println(
            "Status 200-peer steady-state tick benchmark ($iterations iterations): " +
                "before(projectStatusUiState)=%.1f us/tick, after(split telemetry)=%.1f us/tick (%.2fx faster)"
                    .format(beforePerTickUs, afterPerTickUs, beforePerTickUs / afterPerTickUs.coerceAtLeast(0.1)),
        )
        assertTrue(
            "Expected split telemetry path ($afterPerTickUs us/tick) to be faster than full projectStatusUiState ($beforePerTickUs us/tick)",
            afterTotalNs < beforeTotalNs,
        )
    }

    @Test
    fun `projectStatusUiState exposes enabledNetworkCount and failedNetworkId when stopped or failed`() {
        val saved =
            listOf(
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "alpha", networkingMethod = NetworkingMethod.PublicServer),
                    enabled = true,
                ),
                SavedNetwork(
                    id = "net-2",
                    config = NetworkConfig(networkName = "beta", networkingMethod = NetworkingMethod.Manual),
                    enabled = false,
                ),
                SavedNetwork(
                    id = "net-3",
                    config = NetworkConfig(networkName = "gamma", networkingMethod = NetworkingMethod.Standalone),
                    enabled = true,
                ),
            )

        val stopped = projectStatusUiState(states = emptyMap(), savedNetworks = saved)
        assertEquals(2, stopped.enabledNetworkCount)
        assertNull(stopped.failedNetworkId)
        assertTrue(stopped.activeNetworks.isEmpty())

        val failedById =
            projectStatusUiState(
                states = mapOf("net-1" to InstanceState.Error("bind failed")),
                savedNetworks = saved,
            )
        assertEquals(2, failedById.enabledNetworkCount)
        assertEquals("net-1", failedById.failedNetworkId)
        assertEquals("bind failed", failedById.errorMessage)

        val failedByName =
            projectStatusUiState(
                states = mapOf("gamma" to InstanceState.Error("toml parse error")),
                savedNetworks = saved,
            )
        assertEquals("net-3", failedByName.failedNetworkId)
    }

    @Test
    fun `projectStatusUiState exposes activeNetworks metadata for zero-peer recovery`() {
        val saved =
            listOf(
                SavedNetwork(
                    id = "net-standalone",
                    config = NetworkConfig(networkName = "solo", networkingMethod = NetworkingMethod.Standalone),
                    enabled = true,
                ),
                SavedNetwork(
                    id = "net-manual",
                    config = NetworkConfig(networkName = "direct", networkingMethod = NetworkingMethod.Manual),
                    enabled = true,
                ),
            )

        val projected =
            projectStatusUiState(
                states =
                    mapOf(
                        "net-standalone" to InstanceState.Running(NetworkInstanceRunningInfo(running = true)),
                        "net-manual" to InstanceState.Running(NetworkInstanceRunningInfo(running = true)),
                    ),
                savedNetworks = saved,
            )

        assertEquals(2, projected.enabledNetworkCount)
        assertEquals(
            listOf(
                ActiveNetworkMeta(
                    displayName = "direct",
                    savedNetworkId = "net-manual",
                    networkingMethod = NetworkingMethod.Manual,
                ),
                ActiveNetworkMeta(
                    displayName = "solo",
                    savedNetworkId = "net-standalone",
                    networkingMethod = NetworkingMethod.Standalone,
                ),
            ),
            projected.activeNetworks,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `PendingKeyTracker prevents duplicate launches and releases key on success, failure, and cancelled scope`() =
        runTest {
            val tracker = PendingKeyTracker()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val invocations = AtomicInteger(0)

            assertTrue(
                tracker.launchIfIdle(backgroundScope, key = "net-a", dispatcher = dispatcher) {
                    invocations.incrementAndGet()
                    gate.await()
                },
            )
            assertTrue("net-a" in tracker.pendingKeys.value)

            // Duplicate launch for the same key is rejected while in-flight.
            assertFalse(
                tracker.launchIfIdle(backgroundScope, key = "net-a", dispatcher = dispatcher) {
                    invocations.incrementAndGet()
                },
            )
            runCurrent()
            assertEquals(1, invocations.get())

            // Completing normally releases the key and allows subsequent launches.
            gate.complete(Unit)
            runCurrent()
            assertFalse("net-a" in tracker.pendingKeys.value)

            // Failing with an exception also releases the key.
            val failures = mutableListOf<Throwable>()
            val failingScope =
                kotlinx.coroutines.CoroutineScope(
                    kotlinx.coroutines.SupervisorJob() +
                        dispatcher +
                        kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
                            failures.add(throwable)
                        },
                )
            assertTrue(
                tracker.launchIfIdle(failingScope, key = "net-a", dispatcher = dispatcher) {
                    throw IllegalStateException("boom")
                },
            )
            assertTrue("net-a" in tracker.pendingKeys.value)
            runCurrent()
            assertFalse("net-a" in tracker.pendingKeys.value)
            assertEquals(1, failures.size)

            // Launching on an already-cancelled scope does not leak the pending key.
            val cancelledScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job().apply { cancel() })
            assertTrue(
                tracker.launchIfIdle(cancelledScope, key = "net-cancelled", dispatcher = dispatcher) {
                    invocations.incrementAndGet()
                },
            )
            runCurrent()
            assertFalse("net-cancelled" in tracker.pendingKeys.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `deriveSelectedPeerDetailFlow waits for savedNetworks before clearing selectedPeerKey`() =
        runTest {
            val saved =
                SavedNetwork(
                    id = "uuid-office",
                    config = NetworkConfig(networkName = "office"),
                )
            val info =
                NetworkInstanceRunningInfo(
                    routes = listOf(makeRoute(peerId = 2L, hostname = "xtop")),
                    peers = listOf(makePeer(peerId = 2L)),
                )
            val states =
                MutableStateFlow<Map<String, InstanceState>>(
                    mapOf("uuid-office" to InstanceState.Running(info)),
                )
            val uiState = MutableStateFlow(StatusUiState())
            val selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
            val savedNetworks =
                kotlinx.coroutines.flow.flow {
                    kotlinx.coroutines.delay(50)
                    emit(listOf(saved))
                }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val detailFlow =
                deriveSelectedPeerDetailFlow(
                    states = states,
                    uiState = uiState,
                    selectedPeerKey = selectedPeerKey,
                    savedNetworks = savedNetworks,
                    scope = backgroundScope,
                    dispatcher = dispatcher,
                )
            val collectorJob = backgroundScope.launch(dispatcher) { detailFlow.collect {} }

            selectedPeerKey.value = "office" to 2L
            runCurrent()
            assertEquals("office" to 2L, selectedPeerKey.value)
            assertNull(detailFlow.value)

            advanceTimeBy(50)
            runCurrent()
            assertEquals("office" to 2L, selectedPeerKey.value)
            assertNotNull(detailFlow.value)
            assertEquals(
                "xtop",
                detailFlow.value
                    ?.pair
                    ?.route
                    ?.hostname,
            )

            collectorJob.cancel()
        }

    @Test
    fun `resolvePeerDetail handles direct, named relay, blank relay, and missing next-hop routes`() {
        val info =
            NetworkInstanceRunningInfo(
                routes =
                    listOf(
                        makeRoute(peerId = 1L, hostname = "gateway", cost = 1L, nextHopPeerId = 1L),
                        makeRoute(peerId = 2L, hostname = "unrouted-direct", cost = 1L, nextHopPeerId = 0L),
                        makeRoute(peerId = 3L, hostname = "   ", cost = 1L, nextHopPeerId = 3L),
                        makeRoute(peerId = 4L, hostname = "relayed-named", cost = 2L, nextHopPeerId = 1L),
                        makeRoute(peerId = 5L, hostname = "relayed-blank-hop", cost = 2L, nextHopPeerId = 3L),
                        makeRoute(peerId = 6L, hostname = "relayed-missing-hop", cost = 2L, nextHopPeerId = 99L),
                    ),
                peers = emptyList(),
                running = true,
            )
        val states = mapOf("office" to InstanceState.Running(info))

        // Direct peers (nextHopPeerId == peerId or nextHopPeerId == 0L) have null nextHopHostname.
        assertNull(resolvePeerDetailFromStates(states, "office", 1L)?.nextHopHostname)
        assertNull(resolvePeerDetailFromStates(states, "office", 2L)?.nextHopHostname)

        // Relayed peer via named next-hop resolves its hostname.
        assertEquals("gateway", resolvePeerDetailFromStates(states, "office", 4L)?.nextHopHostname)

        // Relayed peer via blank-hostname next-hop falls back to "peer-<nextHopPeerId>".
        assertEquals("peer-3", resolvePeerDetailFromStates(states, "office", 5L)?.nextHopHostname)

        // Relayed peer whose next-hop route is absent returns null so dialog uses formatted fallback.
        assertNull(resolvePeerDetailFromStates(states, "office", 6L)?.nextHopHostname)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `selectedPeerDetail open-state flow suppresses 2s telemetry ticks and flips on close or disconnect`() =
        runTest {
            fun makeState(
                includePeer: Boolean = true,
                rxBytes: Long = 1_000L,
                txBytes: Long = 500L,
                latencyUs: Long = 20_000L,
            ): Map<String, InstanceState> =
                mapOf(
                    "mesh" to
                        InstanceState.Running(
                            NetworkInstanceRunningInfo(
                                routes =
                                    if (includePeer) {
                                        listOf(makeRoute(peerId = 1L, hostname = "gateway"))
                                    } else {
                                        emptyList()
                                    },
                                peers =
                                    if (includePeer) {
                                        listOf(
                                            makePeer(
                                                peerId = 1L,
                                                latencyUs = latencyUs,
                                                rxBytes = rxBytes,
                                                txBytes = txBytes,
                                            ),
                                        )
                                    } else {
                                        emptyList()
                                    },
                                running = true,
                            ),
                        ),
                )

            val statesFlow = MutableStateFlow(makeState(rxBytes = 1_000L, txBytes = 500L, latencyUs = 20_000L))
            val uiStateFlow = MutableStateFlow(projectStatusUiState(statesFlow.value))
            val selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val detailFlow =
                deriveSelectedPeerDetailFlow(
                    states = statesFlow,
                    uiState = uiStateFlow,
                    selectedPeerKey = selectedPeerKey,
                    scope = backgroundScope,
                    dispatcher = testDispatcher,
                )

            val openEmissions = mutableListOf<Boolean>()
            val detailEmissions = mutableListOf<PeerDetailData?>()
            val openJob =
                backgroundScope.launch(testDispatcher) {
                    detailFlow
                        .map { it != null }
                        .distinctUntilChanged()
                        .collect { openEmissions.add(it) }
                }
            val detailJob =
                backgroundScope.launch(testDispatcher) {
                    detailFlow.collect { detailEmissions.add(it) }
                }
            runCurrent()
            assertEquals(listOf(false), openEmissions)
            assertEquals(0, statesFlow.subscriptionCount.value)

            // Open dialog -> open-state flips once to true.
            selectedPeerKey.value = "mesh" to 1L
            runCurrent()
            assertEquals(listOf(false, true), openEmissions)
            assertEquals(1, statesFlow.subscriptionCount.value)

            // Multiple 2-second telemetry ticks update detailFlow without re-emitting open-state.
            statesFlow.value = makeState(rxBytes = 5_000L, txBytes = 2_000L, latencyUs = 35_000L)
            runCurrent()
            statesFlow.value = makeState(rxBytes = 12_000L, txBytes = 8_000L, latencyUs = 50_000L)
            runCurrent()
            assertEquals(listOf(false, true), openEmissions)
            assertEquals(
                12_000L,
                detailEmissions
                    .last()
                    ?.pair
                    ?.defaultConn
                    ?.stats
                    ?.rxBytesLong,
            )

            // Peer drops offline -> detail emits null, open-state flips back to false, subscription releases.
            statesFlow.value = makeState(includePeer = false)
            runCurrent()
            assertEquals(listOf(false, true, false), openEmissions)
            assertNull(selectedPeerKey.value)
            assertEquals(0, statesFlow.subscriptionCount.value)

            openJob.cancel()
            detailJob.cancel()
        }
}
