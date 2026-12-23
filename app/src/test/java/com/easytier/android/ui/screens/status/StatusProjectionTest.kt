package com.easytier.android.ui.screens.status

import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.LatencyTier
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerFeatureFlag
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.PeerLatencyBadge
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.TunnelInfo
import com.easytier.android.data.model.peerRoutePairs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
    ): Route =
        Route(
            peerId = peerId,
            ipv4Addr = ipAddr?.let { Ipv4Inet(address = Ipv4Addr(it), networkLength = 24) },
            nextHopPeerId = nextHopPeerId,
            cost = cost,
            pathLatency = pathLatency,
            hostname = hostname,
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
        assertTrue(ui2.rxTotal > ui1.rxTotal)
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
        assertEquals(listOf("net-a", "net-b"), projected.running.map { it.first })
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
    fun `resolvePeerDetail computes hostnames on demand and returns null for unknown peer`() {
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
        val uiState = projectStatusUiState(mapOf("office" to InstanceState.Running(info)))

        // Dialog closed: StatusUiState carries no hostname map.
        assertEquals(2, uiState.peers.size)
        assertEquals(500L, uiState.rxTotal)
        assertEquals(700L, uiState.txTotal)
        assertTrue(uiState.hasDirectPeer)

        // Dialog opened: resolvePeerDetail builds hostnames and Pair on demand.
        val detail = resolvePeerDetail(uiState.running, "office", 2L)
        assertNotNull(detail)
        assertEquals("office", detail!!.network)
        assertEquals(2L, detail.pair.route.peerId)
        assertEquals("gateway", detail.hostnames[1L])
        assertEquals("peer-2", detail.hostnames[2L])

        // Missing peer or network returns null safely.
        assertNull(resolvePeerDetail(uiState.running, "office", 999L))
        assertNull(resolvePeerDetail(uiState.running, "unknown", 1L))
    }

    @Test
    fun `empty states capture starting and error metadata`() {
        val startingState = projectStatusUiState(mapOf("m" to InstanceState.Starting))
        assertTrue(startingState.running.isEmpty())
        assertTrue(startingState.isStarting)
        assertNull(startingState.errorMessage)

        val errorState = projectStatusUiState(mapOf("m" to InstanceState.Error("boom")))
        assertTrue(errorState.running.isEmpty())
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
}
