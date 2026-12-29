package com.easytier.android.core.engine

import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkInstanceRunningInfoMap
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.RuntimeJson
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.peerRoutePairs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierEnginePollingTest {
    @Test
    fun `fast bootstrap window uses 500ms until all instances settle`() {
        assertEquals(
            EasyTierEngine.FAST_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                inFastWindow = true,
                allSettled = false,
                idleBackoffSteps = 0,
            ),
        )
        // Once settled, foreground uses 2000ms even inside fast window
        assertEquals(
            EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                inFastWindow = true,
                allSettled = true,
                idleBackoffSteps = 0,
            ),
        )
    }

    @Test
    fun `background backs off from 5s converging to 30s idle and 60s deep idle`() {
        assertEquals(
            EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = 0,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 1,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 2,
            ),
        )
    }

    @Test
    fun `isSameTopologyState ignores byte counters and latency jitter but detects ip or route changes`() {
        val ip1 = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)
        val ip2 = Ipv4Inet(Ipv4Addr(0x0A909009L), 24)

        val s1 =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip1),
                    routes = listOf(Route(peerId = 10, proxyCidrs = listOf("192.168.1.0/24"), pathLatency = 20)),
                    peers = listOf(PeerInfo(peerId = 10, conns = listOf(PeerConnInfo(stats = PeerConnStats("100", "200", "9000"))))),
                ),
            )
        val s2 =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip1),
                    routes = listOf(Route(peerId = 10, proxyCidrs = listOf("192.168.1.0/24"), pathLatency = 45)),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 10,
                                conns =
                                    listOf(
                                        PeerConnInfo(
                                            stats = PeerConnStats("88888", "99999", "12000"),
                                            lossRate = 0.05f,
                                        ),
                                    ),
                            ),
                        ),
                ),
            )
        assertTrue(EasyTierEngine.isSameTopologyState(s1, s2))

        val s3 =
            InstanceState.Running(
                s1.info.copy(myNodeInfo = MyNodeInfo(virtualIpv4 = ip2)),
            )
        assertFalse(EasyTierEngine.isSameTopologyState(s1, s3))

        val s4 =
            InstanceState.Running(
                s1.info.copy(routes = listOf(Route(peerId = 10, proxyCidrs = listOf("192.168.1.0/24", "10.8.0.0/16")))),
            )
        assertFalse(EasyTierEngine.isSameTopologyState(s1, s4))
    }

    @Test
    fun `background unsettled instance backs off from 5s converging to 30s idle and 60s deep idle`() {
        val threshold = EasyTierEngine.MAX_BG_CONVERGING_STEPS
        assertEquals(
            EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = threshold - 1,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = threshold,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = threshold + 1,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = threshold + 2,
            ),
        )
    }

    @Test
    fun `isSameTopologyState treats reordered identical routes as unchanged and detects content diff`() {
        val ip = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)
        val r1 =
            Route(
                peerId = 1,
                ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A909003L), 24),
                nextHopPeerId = 1,
                cost = 1,
                proxyCidrs = listOf("10.1.0.0/16"),
                pathLatency = 12,
            )
        val r2 =
            Route(
                peerId = 2,
                ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A909004L), 24),
                nextHopPeerId = 1,
                cost = 2,
                proxyCidrs = listOf("192.168.10.0/24"),
                pathLatency = 35,
            )
        val r3 =
            Route(
                peerId = 3,
                ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A909005L), 24),
                nextHopPeerId = 3,
                cost = 1,
                proxyCidrs = emptyList(),
                pathLatency = 8,
            )

        val base =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes = listOf(r1, r2, r3),
                ),
            )
        val reordered =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes =
                        listOf(
                            r1.copy(pathLatency = 99),
                            r3.copy(pathLatency = 15),
                            r2.copy(pathLatency = 10),
                        ),
                ),
            )
        assertTrue(EasyTierEngine.isSameTopologyState(base, reordered))

        val changedHostnameReordered =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes =
                        listOf(
                            r1.copy(pathLatency = 99),
                            r3.copy(hostname = "node-3"),
                            r2.copy(pathLatency = 10),
                        ),
                ),
            )
        assertFalse(EasyTierEngine.isSameTopologyState(base, changedHostnameReordered))

        val changedCost =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes = listOf(r1, r3, r2.copy(cost = 3)),
                ),
            )
        assertFalse(EasyTierEngine.isSameTopologyState(base, changedCost))

        val duplicateMismatch =
            InstanceState.Running(
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes = listOf(r1, r1, r2),
                ),
            )
        assertFalse(EasyTierEngine.isSameTopologyState(base, duplicateMismatch))
    }

    @Test
    fun `isSameTopologyState detects route hostname changes while ignoring byte counters and latency`() =
        runBlocking {
            val ip = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)
            val peerIp = Ipv4Inet(Ipv4Addr(0x0A909001L), 24)
            val baseInfo =
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = ip),
                    routes =
                        listOf(
                            Route(
                                peerId = 10,
                                ipv4Addr = peerIp,
                                nextHopPeerId = 10,
                                cost = 1,
                                hostname = "tokyo-gw-01",
                                proxyCidrs = listOf("0.0.0.0/0"),
                                pathLatency = 15,
                            ),
                        ),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 10,
                                conns = listOf(PeerConnInfo(stats = PeerConnStats("1024", "2048", "15000"))),
                            ),
                        ),
                )
            val trafficAndLatencyOnly =
                baseInfo.copy(
                    routes = listOf(baseInfo.routes.single().copy(pathLatency = 65)),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 10,
                                conns = listOf(PeerConnInfo(stats = PeerConnStats("999999", "888888", "65000"))),
                            ),
                        ),
                )
            val hostnameChanged =
                baseInfo.copy(
                    routes = listOf(baseInfo.routes.single().copy(hostname = "tokyo-gw-02")),
                )

            assertTrue(
                EasyTierEngine.isSameTopologyState(
                    InstanceState.Running(baseInfo),
                    InstanceState.Running(trafficAndLatencyOnly),
                ),
            )
            assertFalse(
                EasyTierEngine.isSameTopologyState(
                    InstanceState.Running(baseInfo),
                    InstanceState.Running(hostnameChanged),
                ),
            )

            val engine = EasyTierEngine()
            try {
                engine.setForeground(true)
                engine.setLiveTelemetryActive(true)
                engine.registerRunningInstance("mesh", baseInfo)

                val topologyEmissions = mutableListOf<Map<String, InstanceState>>()
                val job =
                    launch(Dispatchers.Unconfined) {
                        engine.topologyStates.collect { topologyEmissions.add(it) }
                    }
                assertEquals(1, topologyEmissions.size)

                engine.applyPolledInfos(mapOf("mesh" to trafficAndLatencyOnly), nowElapsed = 2_000L)
                assertEquals(1, topologyEmissions.size)

                engine.applyPolledInfos(mapOf("mesh" to hostnameChanged), nowElapsed = 4_000L)
                assertEquals(2, topologyEmissions.size)
                val latestRoute =
                    (topologyEmissions.last()["mesh"] as InstanceState.Running).info.routes.single()
                assertEquals("tokyo-gw-02", latestRoute.hostname)

                job.cancel()
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `foreground without live telemetry uses background backoff intervals while keeping fast bootstrap`() {
        assertEquals(
            EasyTierEngine.FAST_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = false,
                inFastWindow = true,
                allSettled = false,
                idleBackoffSteps = 0,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = 0,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 0,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 1,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 2,
            ),
        )
        assertEquals(
            EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = true,
                isLiveTelemetryActive = true,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 2,
            ),
        )
    }

    @Test
    fun `topologyStates suppresses traffic and latency ticks but emits on ip route peer-connection and error changes`() =
        runBlocking {
            val engine = EasyTierEngine()
            try {
                val ip1 = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)
                val ip2 = Ipv4Inet(Ipv4Addr(0x0A909009L), 24)
                val baseInfo =
                    NetworkInstanceRunningInfo(
                        running = true,
                        myNodeInfo = MyNodeInfo(virtualIpv4 = ip1),
                    )

                engine.setForeground(true)
                engine.setLiveTelemetryActive(true)
                engine.registerRunningInstance("mesh", baseInfo)

                val stateEmissions = mutableListOf<Map<String, InstanceState>>()
                val topologyEmissions = mutableListOf<Map<String, InstanceState>>()
                val stateJob =
                    launch(Dispatchers.Unconfined) {
                        engine.states.collect { stateEmissions.add(it) }
                    }
                val topologyJob =
                    launch(Dispatchers.Unconfined) {
                        engine.topologyStates.collect { topologyEmissions.add(it) }
                    }

                // Initial replay = 1 emission each
                assertEquals(1, stateEmissions.size)
                assertEquals(1, topologyEmissions.size)

                // 1. Initial peer connection (peers empty -> non-empty): must emit on both flows
                val peerConnected =
                    baseInfo.copy(
                        peers =
                            listOf(
                                PeerInfo(
                                    peerId = 10,
                                    conns = listOf(PeerConnInfo(stats = PeerConnStats("100", "200", "9000"))),
                                ),
                            ),
                    )
                engine.applyPolledInfos(mapOf("mesh" to peerConnected), nowElapsed = 1_000L)
                assertEquals(2, stateEmissions.size)
                assertEquals(2, topologyEmissions.size)

                // 2. Only rxBytesLong / txBytesLong change: states emits, topologyStates suppresses
                val trafficTick =
                    peerConnected.copy(
                        peers =
                            listOf(
                                PeerInfo(
                                    peerId = 10,
                                    conns = listOf(PeerConnInfo(stats = PeerConnStats("50000", "80000", "9500"))),
                                ),
                            ),
                    )
                engine.applyPolledInfos(mapOf("mesh" to trafficTick), nowElapsed = 3_000L)
                assertEquals(3, stateEmissions.size)
                assertEquals(2, topologyEmissions.size)

                // 3. Route added: topologyStates emits
                val withRoute =
                    trafficTick.copy(
                        routes = listOf(Route(peerId = 10, proxyCidrs = listOf("192.168.1.0/24"), pathLatency = 15)),
                    )
                engine.applyPolledInfos(mapOf("mesh" to withRoute), nowElapsed = 5_000L)
                assertEquals(4, stateEmissions.size)
                assertEquals(3, topologyEmissions.size)

                // 4. Only pathLatency and traffic counters change: states emits, topologyStates suppresses
                val latencyTick =
                    withRoute.copy(
                        routes = listOf(Route(peerId = 10, proxyCidrs = listOf("192.168.1.0/24"), pathLatency = 88)),
                        peers =
                            listOf(
                                PeerInfo(
                                    peerId = 10,
                                    conns = listOf(PeerConnInfo(stats = PeerConnStats("60000", "90000", "11000"))),
                                ),
                            ),
                    )
                engine.applyPolledInfos(mapOf("mesh" to latencyTick), nowElapsed = 7_000L)
                assertEquals(5, stateEmissions.size)
                assertEquals(3, topologyEmissions.size)

                // 5. Virtual IP changes: topologyStates emits
                val ipChanged = latencyTick.copy(myNodeInfo = MyNodeInfo(virtualIpv4 = ip2))
                engine.applyPolledInfos(mapOf("mesh" to ipChanged), nowElapsed = 9_000L)
                assertEquals(6, stateEmissions.size)
                assertEquals(4, topologyEmissions.size)

                // 6. Instance stops with error: topologyStates emits Error
                val errored = ipChanged.copy(running = false, errorMsg = "disconnected")
                engine.applyPolledInfos(mapOf("mesh" to errored), nowElapsed = 11_000L)
                assertEquals(7, stateEmissions.size)
                assertEquals(5, topologyEmissions.size)
                assertEquals(InstanceState.Error("disconnected"), topologyEmissions.last()["mesh"])

                stateJob.cancel()
                topologyJob.cancel()
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `leaving live telemetry route backs off to 30s and 60s and returning wakes immediately`() {
        val engine = EasyTierEngine()
        try {
            val settled =
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)),
                    routes = listOf(Route(peerId = 1, proxyCidrs = listOf("10.0.0.0/24"), pathLatency = 10)),
                )
            engine.setForeground(true)
            engine.setLiveTelemetryActive(true)
            engine.registerRunningInstance("mesh", settled)
            // Drain any initial signal
            engine.pollWakeSignal.tryReceive()
            assertEquals(EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Navigate to a non-telemetry route while still in foreground
            engine.setLiveTelemetryActive(false)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Two topology-unchanged ticks advance backoff to 60s deep idle
            engine.applyPolledInfos(
                mapOf("mesh" to settled.copy(routes = listOf(settled.routes.first().copy(pathLatency = 20)))),
                nowElapsed = 2_000L,
            )
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            engine.applyPolledInfos(
                mapOf("mesh" to settled.copy(routes = listOf(settled.routes.first().copy(pathLatency = 30)))),
                nowElapsed = 32_000L,
            )
            assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            assertFalse(engine.pollWakeSignal.tryReceive().isSuccess)

            // Return to NetworksScreen / StatusScreen: immediate wake signal + 2s interval
            engine.setLiveTelemetryActive(true)
            assertTrue(engine.pollWakeSignal.tryReceive().isSuccess)
            assertEquals(EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Backgrounding app drops back to 30s, foregrounding again wakes immediately
            engine.setForeground(false)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            engine.setForeground(true)
            assertTrue(engine.pollWakeSignal.tryReceive().isSuccess)
            assertEquals(EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `trimmed and legacy full JNI JSON payloads decode to identical state and topology outputs`() {
        val coreInstanceFields =
            """
            "dev_name":"tun0",
            "my_node_info":{
              "virtual_ipv4":{"address":{"addr":177246210},"network_length":24},
              "hostname":"pixel",
              "version":"2.3.1",
              "stun_info":{"udp_nat_type":"FullCone","tcp_nat_type":"Unknown","public_ip":["1.2.3.4"]},
              "listeners":[{"url":"tcp://0.0.0.0:11010"}],
              "peer_id":100
            },
            "routes":[
              {
                "peer_id":20,
                "ipv4_addr":{"address":{"addr":177246215},"network_length":24},
                "next_hop_peer_id":20,
                "cost":1,
                "path_latency":18,
                "proxy_cidrs":["192.168.1.0/24"],
                "hostname":"peer-b",
                "version":"2.3.1"
              },
              {
                "peer_id":10,
                "ipv4_addr":{"address":{"addr":177246211},"network_length":24},
                "next_hop_peer_id":10,
                "cost":1,
                "path_latency":9,
                "proxy_cidrs":[],
                "hostname":"relay-a",
                "version":"2.3.1",
                "feature_flag":{"is_public_server":true,"avoid_relay_data":false}
              }
            ],
            "peers":[
              {
                "peer_id":20,
                "conns":[
                  {
                    "conn_id":"conn-20",
                    "tunnel":{"tunnel_type":"udp"},
                    "stats":{"rx_bytes":"4096","tx_bytes":"2048","latency_us":"18000"},
                    "loss_rate":0.0,
                    "is_client":true,
                    "is_closed":false
                  }
                ]
              }
            ],
            "running":true,
            "error_msg":null
            """.trimIndent()

        val trimmedPayload = """{"map":{"mesh":{$coreInstanceFields}}}"""
        val legacyFullPayload =
            """
            {
              "map":{
                "mesh":{
                  $coreInstanceFields,
                  "events":["{\"time\":\"2026-12-22T00:00:00Z\",\"event\":\"PeerAdded\"}"],
                  "peer_route_pairs":[{"route":{"peer_id":20},"peer":{"peer_id":20,"conns":[]}}],
                  "foreign_network_summary":{"infos":{"10":{"foreign_peer_ids":[99]}}}
                }
              }
            }
            """.trimIndent()

        val trimmedMap = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(trimmedPayload)
        val legacyMap = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(legacyFullPayload)

        assertEquals(legacyMap, trimmedMap)

        val trimmedInfo = trimmedMap.map.getValue("mesh")
        val legacyInfo = legacyMap.map.getValue("mesh")
        assertEquals(legacyInfo.peerRoutePairs(), trimmedInfo.peerRoutePairs())
        assertEquals(listOf(10L, 20L), trimmedInfo.peerRoutePairs().map { it.route.peerId })
        assertEquals("conn-20", trimmedInfo.peerRoutePairs()[1].defaultConn?.connId)

        val trimmedEngine = EasyTierEngine()
        val legacyEngine = EasyTierEngine()
        try {
            trimmedEngine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))
            legacyEngine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))

            trimmedEngine.applyPolledInfos(trimmedMap.map, nowElapsed = 1_000L)
            legacyEngine.applyPolledInfos(legacyMap.map, nowElapsed = 1_000L)

            assertEquals(legacyEngine.states.value, trimmedEngine.states.value)
            assertEquals(legacyEngine.topologyStates.value, trimmedEngine.topologyStates.value)
            assertTrue(
                EasyTierEngine.isSameTopologyState(
                    trimmedEngine.states.value["mesh"],
                    legacyEngine.states.value["mesh"],
                ),
            )
        } finally {
            trimmedEngine.shutdown()
            legacyEngine.shutdown()
        }
    }

    @Test
    fun `empty map and spliced escaped instance names decode cleanly`() {
        val emptyMap = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>("""{"map":{}}""")
        assertTrue(emptyMap.map.isEmpty())

        val splicedEscapedPayload =
            """{"map":{"net \"a\"\\b\nc":{"dev_name":"tun0","running":true},"backup":{"running":false,"error_msg":"disconnected"}}}"""
        val decoded = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(splicedEscapedPayload)

        assertEquals(2, decoded.map.size)
        val escapedEntry = decoded.map.getValue("net \"a\"\\b\nc")
        assertTrue(escapedEntry.running)
        assertEquals("tun0", escapedEntry.devName)
        assertTrue(escapedEntry.peerRoutePairs().isEmpty())

        val backupEntry = decoded.map.getValue("backup")
        assertFalse(backupEntry.running)
        assertEquals("disconnected", backupEntry.errorMsg)
    }

    @Test
    fun `onPhysicalNetworkChanged invokes native STUN refresh when running and skips when idle`() {
        var refreshCalls = 0
        var wakeCalls = 0
        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun refreshStunInfo(): Int {
                    refreshCalls++
                    return 1
                }

                override fun getLastError(): String? = null
            }
        val engine =
            EasyTierEngine(
                nativeBridge = bridge,
                ioDispatcher = Dispatchers.Unconfined,
                onPollWake = { wakeCalls++ },
            )
        try {
            // No active instances: skip native STUN refresh and poll wake
            engine.onPhysicalNetworkChanged()
            assertEquals(0, refreshCalls)
            assertEquals(0, wakeCalls)

            // Running instance active: invoke native STUN refresh and wake poll
            engine.registerRunningInstance("mesh-a")
            engine.onPhysicalNetworkChanged()
            assertEquals(1, refreshCalls)
            assertEquals(1, wakeCalls)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `onPhysicalNetworkChanged tolerates UnsatisfiedLinkError from older native libraries`() {
        var wakeCalls = 0
        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun refreshStunInfo(): Int = throw UnsatisfiedLinkError("missing symbol")

                override fun getLastError(): String? = null
            }
        val engine =
            EasyTierEngine(
                nativeBridge = bridge,
                ioDispatcher = Dispatchers.Unconfined,
                onPollWake = { wakeCalls++ },
            )
        try {
            engine.registerRunningInstance("mesh-a")
            engine.onPhysicalNetworkChanged()
            assertEquals(1, wakeCalls)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `onPhysicalNetworkChanged logs ERROR for UnsatisfiedLinkError and WARN for runtime exceptions`() {
        val uleLogs = DiagnosticLogStore()
        var uleWakeCalls = 0
        val uleBridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun refreshStunInfo(): Int =
                    throw UnsatisfiedLinkError("No implementation found for int EasyTierJNI.refreshStunInfo()")

                override fun getLastError(): String? = null
            }
        val uleEngine =
            EasyTierEngine(
                nativeBridge = uleBridge,
                ioDispatcher = Dispatchers.Unconfined,
                onPollWake = { uleWakeCalls++ },
                diagnosticLogStore = uleLogs,
            )
        try {
            uleEngine.registerRunningInstance("mesh-a")
            uleEngine.onPhysicalNetworkChanged()
            assertEquals(1, uleWakeCalls)
            val entries = uleLogs.snapshot()
            assertEquals(1, entries.size)
            assertEquals(DiagnosticLogLevel.ERROR, entries[0].level)
            assertTrue(entries[0].message.contains("refreshStunInfo"))
        } finally {
            uleEngine.shutdown()
        }

        val runtimeLogs = DiagnosticLogStore()
        var runtimeWakeCalls = 0
        val runtimeBridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun refreshStunInfo(): Int = throw IllegalStateException("socket temporarily unavailable")

                override fun getLastError(): String? = null
            }
        val runtimeEngine =
            EasyTierEngine(
                nativeBridge = runtimeBridge,
                ioDispatcher = Dispatchers.Unconfined,
                onPollWake = { runtimeWakeCalls++ },
                diagnosticLogStore = runtimeLogs,
            )
        try {
            runtimeEngine.registerRunningInstance("mesh-a")
            runtimeEngine.onPhysicalNetworkChanged()
            assertEquals(1, runtimeWakeCalls)
            val entries = runtimeLogs.snapshot()
            assertEquals(1, entries.size)
            assertEquals(DiagnosticLogLevel.WARN, entries[0].level)
            assertTrue(entries[0].message.contains("socket temporarily unavailable"))
        } finally {
            runtimeEngine.shutdown()
        }
    }

    @Test
    fun `start with enableFastBootstrap false skips 500ms fast polling in background`() =
        runBlocking {
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            var nowMs = 10_000L
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { nowMs },
                )
            val net =
                SavedNetwork(
                    id = "bg-recover",
                    config = NetworkConfig(networkName = "bg-recover"),
                    enabled = true,
                )
            try {
                engine.setForeground(false)
                val result =
                    engine.start(
                        network = net,
                        toml = "instance_name = \"bg-recover\"",
                        resetIdleClock = false,
                        enableFastBootstrap = false,
                    )
                assertTrue(result.isSuccess)
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
                assertTrue(engine.currentPollIntervalMs() != EasyTierEngine.FAST_POLL_INTERVAL_MS)

                // Default enableFastBootstrap = true still enters 500ms fast bootstrap window.
                nowMs = 20_000L
                engine.stop("bg-recover")
                val normalStart =
                    engine.start(
                        network = net,
                        toml = "instance_name = \"bg-recover\"",
                    )
                assertTrue(normalStart.isSuccess)
                assertEquals(EasyTierEngine.FAST_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `identical poll JSON skips decode while advancing background backoff and refreshes on live telemetry`() {
        val settledPayload =
            """
            {
              "map": {
                "mesh": {
                  "dev_name": "tun0",
                  "my_node_info": {
                    "virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24},
                    "hostname": "pixel"
                  },
                  "peers": [
                    {
                      "peer_id": 10,
                      "conns": [
                        {"stats": {"rx_bytes": "1024", "tx_bytes": "2048", "latency_us": "15000"}}
                      ]
                    }
                  ],
                  "running": true
                }
              }
            }
            """.trimIndent()
        val updatedTrafficPayload = settledPayload.replace("\"1024\"", "\"51200\"")

        var currentPayload = settledPayload
        var decodeCalls = 0
        var nowMs = 1_000L
        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = currentPayload

                override fun getLastError(): String? = null
            }
        val engine =
            EasyTierEngine(
                nativeBridge = bridge,
                ioDispatcher = Dispatchers.Unconfined,
                clockMs = { nowMs },
                decodeRuntimeInfos = { raw ->
                    decodeCalls++
                    RuntimeJson.json.decodeFromString(raw)
                },
            )
        try {
            engine.setForeground(false)
            engine.setLiveTelemetryActive(false)
            engine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))

            // First background poll decodes and settles virtual IP (topology changed -> backoff 0 -> 30s).
            engine.pollOnce()
            assertEquals(1, decodeCalls)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Traffic-only change in background decodes once, suppresses _states emission, and advances backoff to 1 (still 30s).
            currentPayload = updatedTrafficPayload
            nowMs = 5_000L
            engine.pollOnce()
            assertEquals(2, decodeCalls)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            val staleBgStats =
                (engine.states.value["mesh"] as InstanceState.Running)
                    .info
                    .peers
                    .first()
                    .conns
                    .first()
                    .stats
            assertEquals(1024L, staleBgStats?.rxBytesLong)

            // Consecutive identical raw JSON skips decode, yet still increments idleBackoffSteps -> 60s deep idle.
            nowMs = 35_000L
            engine.pollOnce()
            assertEquals(2, decodeCalls)
            assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Another identical payload remains at 60s deep idle with zero extra decodes.
            nowMs = 95_000L
            engine.pollOnce()
            assertEquals(2, decodeCalls)
            assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Transitioning from background to live telemetry invalidates cache so identical raw JSON re-decodes and emits fresh bytes.
            engine.setForeground(true)
            engine.setLiveTelemetryActive(true)
            assertEquals(EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            nowMs = 96_000L
            engine.pollOnce()
            assertEquals(3, decodeCalls)
            val freshLiveStats =
                (engine.states.value["mesh"] as InstanceState.Running)
                    .info
                    .peers
                    .first()
                    .conns
                    .first()
                    .stats
            assertEquals(51_200L, freshLiveStats?.rxBytesLong)

            // In live telemetry mode, consecutive identical payload skips decode again.
            nowMs = 98_000L
            engine.pollOnce()
            assertEquals(3, decodeCalls)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `malformed poll JSON does not cache and start stop restart invalidate cached raw JSON`() =
        runBlocking {
            val payload =
                """
                {
                  "map": {
                    "net-a": {
                      "my_node_info": {"virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24}},
                      "running": true
                    },
                    "net-b": {
                      "my_node_info": {"virtual_ipv4": {"address": {"addr": 177246211}, "network_length": 24}},
                      "running": true
                    }
                  }
                }
                """.trimIndent()
            var currentPayload = "{not valid json"
            var decodeCalls = 0
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = currentPayload

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    decodeRuntimeInfos = { raw ->
                        decodeCalls++
                        RuntimeJson.json.decodeFromString(raw)
                    },
                )
            val netA = SavedNetwork(id = "net-a", config = NetworkConfig(networkName = "net-a"), enabled = true)
            val netB = SavedNetwork(id = "net-b", config = NetworkConfig(networkName = "net-b"), enabled = true)
            try {
                engine.setForeground(true)
                engine.setLiveTelemetryActive(true)
                engine.registerRunningInstance("net-a")

                // Failed decode must not populate cache.
                engine.pollOnce()
                engine.pollOnce()
                assertEquals(2, decodeCalls)

                // Valid payload caches on first decode and skips on second.
                currentPayload = payload
                engine.pollOnce()
                engine.pollOnce()
                assertEquals(3, decodeCalls)

                // Starting another instance invalidates cache (triggers fresh decode, then re-caches).
                val beforeStart = decodeCalls
                engine.start(netB, "instance_name = \"net-b\"")
                engine.pollOnce()
                assertEquals(beforeStart + 1, decodeCalls)
                engine.pollOnce()
                assertEquals(beforeStart + 1, decodeCalls)

                // Stopping an instance invalidates cache.
                val beforeStop = decodeCalls
                engine.stop("net-b")
                engine.pollOnce()
                assertEquals(beforeStop + 1, decodeCalls)
                engine.pollOnce()
                assertEquals(beforeStop + 1, decodeCalls)

                // Restarting an instance invalidates cache (triggers fresh decode, then re-caches).
                val beforeRestart = decodeCalls
                engine.restart(netA, "instance_name = \"net-a\"")
                engine.pollOnce()
                assertEquals(beforeRestart + 1, decodeCalls)
                engine.pollOnce()
                assertEquals(beforeRestart + 1, decodeCalls)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `screen-off settled backoff reaches deeper interval while screen-on stays at 60s`() {
        // Step 1 -> 30s, step 2 -> 60s, step 3+ -> 300s when screen is off and settled.
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 1,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 2,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 3,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        // With screen interactive, step 3+ stays capped at 60s deep idle.
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = true,
                idleBackoffSteps = 3,
                isLiveTelemetryActive = false,
                isScreenInteractive = true,
            ),
        )
    }

    @Test
    fun `unsettled instances and fast bootstrap windows preserve 500ms and 5s intervals when screen is off`() {
        assertEquals(
            EasyTierEngine.FAST_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = true,
                allSettled = false,
                idleBackoffSteps = 0,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = 0,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = EasyTierEngine.MAX_BG_CONVERGING_STEPS - 1,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        // After 12 converging steps, unsettled screen-off steps through 30s -> 60s -> 300s.
        assertEquals(
            EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = EasyTierEngine.MAX_BG_CONVERGING_STEPS,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = EasyTierEngine.MAX_BG_CONVERGING_STEPS + 2,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        assertEquals(
            EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = EasyTierEngine.MAX_BG_CONVERGING_STEPS + 3,
                isLiveTelemetryActive = false,
                isScreenInteractive = false,
            ),
        )
        // With screen interactive, unsettled instances remain capped at 60s deep idle.
        assertEquals(
            EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS,
            EasyTierEngine.computePollIntervalMs(
                isForeground = false,
                inFastWindow = false,
                allSettled = false,
                idleBackoffSteps = EasyTierEngine.MAX_BG_CONVERGING_STEPS + 3,
                isLiveTelemetryActive = false,
                isScreenInteractive = true,
            ),
        )
    }

    @Test
    fun `setScreenInteractive true wakes polling and restores background or foreground cadence`() {
        var wakeCalls = 0
        val engine =
            EasyTierEngine(
                ioDispatcher = Dispatchers.Unconfined,
                onPollWake = { wakeCalls++ },
            )
        try {
            val settled =
                NetworkInstanceRunningInfo(
                    running = true,
                    myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)),
                    routes = listOf(Route(peerId = 1, proxyCidrs = listOf("10.0.0.0/24"), pathLatency = 10)),
                )
            engine.setForeground(false)
            engine.setLiveTelemetryActive(false)
            engine.registerRunningInstance("mesh", settled)
            engine.pollWakeSignal.tryReceive()
            wakeCalls = 0

            // Transition to screen off does not wake polling unnecessarily.
            engine.setScreenInteractive(false)
            assertEquals(0, wakeCalls)
            assertFalse(engine.pollWakeSignal.tryReceive().isSuccess)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Three topology-unchanged ticks advance backoff: 30s -> 30s -> 60s -> 300s.
            engine.applyPolledInfos(mapOf("mesh" to settled), nowElapsed = 2_000L)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            engine.applyPolledInfos(mapOf("mesh" to settled), nowElapsed = 32_000L)
            assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            engine.applyPolledInfos(mapOf("mesh" to settled), nowElapsed = 92_000L)
            assertEquals(EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Screen on resets backoff, emits wake signal, and restores 30s background cadence.
            engine.setScreenInteractive(true)
            assertEquals(1, wakeCalls)
            assertTrue(engine.pollWakeSignal.tryReceive().isSuccess)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Redundant setScreenInteractive(true) does not emit duplicate wake signals.
            engine.setScreenInteractive(true)
            assertEquals(1, wakeCalls)
            assertFalse(engine.pollWakeSignal.tryReceive().isSuccess)

            // Returning to foreground live telemetry restores 2s cadence.
            engine.setForeground(true)
            engine.setLiveTelemetryActive(true)
            assertEquals(EasyTierEngine.FOREGROUND_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `refreshStatusNow runs pollOnce on ioDispatcher and updates lastActiveTrafficAtMs and topologyStates`() =
        runBlocking {
            val basePayload =
                """
                {
                  "map": {
                    "mesh": {
                      "my_node_info": {"virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24}},
                      "routes": [{"peer_id": 10, "proxy_cidrs": ["192.168.1.0/24"], "path_latency": 12}],
                      "peers": [
                        {
                          "peer_id": 10,
                          "conns": [
                            {"stats": {"rx_bytes": "1024", "tx_bytes": "1024", "latency_us": "12000"}}
                          ]
                        }
                      ],
                      "running": true
                    }
                  }
                }
                """.trimIndent()
            val burstPayload =
                basePayload
                    .replace("\"1024\"", "\"524288\"")
                    .replace("192.168.1.0/24", "192.168.2.0/24")
            var currentPayload = basePayload
            var collectCalls = 0
            var nowMs = 10_000L
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? {
                        collectCalls++
                        return currentPayload
                    }

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMs = { nowMs },
                )
            try {
                // No running instances -> refreshStatusNow is a no-op.
                assertFalse(engine.hasRunningInstances())
                engine.refreshStatusNow()
                assertEquals(0, collectCalls)

                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))
                engine.markTrafficActiveNow(10_000L)
                assertTrue(engine.hasRunningInstances())

                // Initial baseline sample establishes traffic baseline and initial route topology.
                engine.refreshStatusNow()
                assertEquals(1, collectCalls)
                assertEquals(10_000L, engine.lastActiveTrafficAtMs.value)
                val initialRoutes = (engine.topologyStates.value["mesh"] as InstanceState.Running).info.routes
                assertEquals(listOf("192.168.1.0/24"), initialRoutes.single().proxyCidrs)

                // Active traffic burst + route update reflected immediately by refreshStatusNow().
                currentPayload = burstPayload
                nowMs = 310_000L
                engine.refreshStatusNow()
                assertEquals(2, collectCalls)
                assertEquals(310_000L, engine.lastActiveTrafficAtMs.value)
                val updatedRoutes = (engine.topologyStates.value["mesh"] as InstanceState.Running).info.routes
                assertEquals(listOf("192.168.2.0/24"), updatedRoutes.single().proxyCidrs)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `expectsVirtualIpv4 reflects noTun dhcp and virtualIpv4 combinations`() {
        assertTrue(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = true, noTun = null)))
        assertTrue(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = true, noTun = false)))
        assertTrue(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = false, virtualIpv4 = "10.144.144.1", noTun = false)))
        assertFalse(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = true, noTun = true)))
        assertFalse(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = false, virtualIpv4 = "10.144.144.1", noTun = true)))
        assertFalse(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = false, virtualIpv4 = null, noTun = false)))
        assertFalse(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = false, virtualIpv4 = "", noTun = null)))
        assertFalse(EasyTierEngine.expectsVirtualIpv4(NetworkConfig(dhcp = false, virtualIpv4 = "   ", noTun = false)))
    }

    @Test
    fun `proxy mode noTun and static no-ipv4 instances settle immediately and reach 300s screen-off backoff`() =
        runBlocking {
            var nowMs = 1_000L
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMs = { nowMs },
                )
            val noTunNet =
                SavedNetwork(
                    id = "proxy-no-tun",
                    config = NetworkConfig(networkName = "proxy-no-tun", dhcp = true, noTun = true),
                )
            val staticNoIpNet =
                SavedNetwork(
                    id = "static-no-ip",
                    config = NetworkConfig(networkName = "static-no-ip", dhcp = false, virtualIpv4 = "   ", noTun = false),
                )
            try {
                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.setScreenInteractive(false)

                engine.startBatch(
                    entries =
                        listOf(
                            noTunNet to "instance_name = \"proxy-no-tun\"",
                            staticNoIpNet to "instance_name = \"static-no-ip\"",
                        ),
                    enableFastBootstrap = true,
                )

                // Even within the fast bootstrap window and with virtualIpv4 == null, both are already settled -> 30s.
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                val runningNoIp = NetworkInstanceRunningInfo(running = true)
                // Initial poll transitions NetworkInstanceRunningInfo.running from false -> true (topology change -> step 0, 30s).
                engine.applyPolledInfos(
                    mapOf("proxy-no-tun" to runningNoIp, "static-no-ip" to runningNoIp),
                    nowElapsed = 2_000L,
                )
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // 3 unchanged background polls step: 30s (step 1) -> 60s (step 2) -> 300s (step 3).
                engine.applyPolledInfos(
                    mapOf("proxy-no-tun" to runningNoIp, "static-no-ip" to runningNoIp),
                    nowElapsed = 32_000L,
                )
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                engine.applyPolledInfos(
                    mapOf("proxy-no-tun" to runningNoIp, "static-no-ip" to runningNoIp),
                    nowElapsed = 62_000L,
                )
                assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                engine.applyPolledInfos(
                    mapOf("proxy-no-tun" to runningNoIp, "static-no-ip" to runningNoIp),
                    nowElapsed = 122_000L,
                )
                assertEquals(EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // A peer topology change resets backoff to 30s idle (not 5s converging bursts).
                nowMs = 150_000L
                val withPeerRoute =
                    NetworkInstanceRunningInfo(
                        running = true,
                        routes = listOf(Route(peerId = 2, proxyCidrs = listOf("10.0.0.0/24"))),
                    )
                engine.applyPolledInfos(
                    mapOf("proxy-no-tun" to withPeerRoute, "static-no-ip" to runningNoIp),
                    nowElapsed = nowMs,
                )
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `stalled dhcp instance preserves fast bootstrap and 5s convergence then reaches 300s screen-off backoff`() =
        runBlocking {
            var nowMs = 1_000L
            var wakeCalls = 0
            var collectCalls = 0
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? {
                        collectCalls++
                        return null
                    }

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    onPollWake = { wakeCalls++ },
                    clockMs = { nowMs },
                )
            val dhcpNet =
                SavedNetwork(
                    id = "dhcp-net",
                    config = NetworkConfig(networkName = "dhcp-net", dhcp = true, noTun = false),
                )
            try {
                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.setScreenInteractive(false)

                engine.start(dhcpNet, "instance_name = \"dhcp-net\"", enableFastBootstrap = true)
                // Inside fast bootstrap window with virtualIpv4 == null -> 500ms.
                assertEquals(EasyTierEngine.FAST_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // After fast bootstrap expires, initial poll establishes running = true (step 0 -> 5s).
                nowMs = 20_000L
                val runningNoIp = NetworkInstanceRunningInfo(running = true)
                engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Next 11 unchanged polls (steps 1..11) remain at 5s converging.
                repeat(EasyTierEngine.MAX_BG_CONVERGING_STEPS - 1) { step ->
                    nowMs += 5_000L
                    engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                    assertEquals(
                        "step ${step + 1} should stay at 5s",
                        EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS,
                        engine.currentPollIntervalMs(),
                    )
                }

                // Step 12 and 13 -> 30s idle.
                nowMs += 5_000L
                engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                nowMs += 30_000L
                engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Step 14 -> 60s deep idle.
                nowMs += 30_000L
                engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Step 15 (MAX_BG_CONVERGING_STEPS + 3) -> 300s screen-off backoff.
                nowMs += 60_000L
                engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                assertEquals(EasyTierEngine.BG_SCREEN_OFF_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Turning screen on resets idleBackoffSteps to 0 and wakes the polling loop immediately.
                wakeCalls = 0
                val collectsBeforeScreenOn = collectCalls
                engine.setScreenInteractive(true)
                assertEquals(1, wakeCalls)
                assertTrue(collectCalls > collectsBeforeScreenOn)
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // With screen on, advancing past MAX_BG_CONVERGING_STEPS + 3 stays capped at 60s.
                repeat(EasyTierEngine.MAX_BG_CONVERGING_STEPS + 5) {
                    nowMs += 5_000L
                    engine.applyPolledInfos(mapOf("dhcp-net" to runningNoIp), nowElapsed = nowMs)
                }
                assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Physical network change wakes immediately and enters fast bootstrap window.
                wakeCalls = 0
                val collectsBeforeHandoff = collectCalls
                engine.onPhysicalNetworkChanged()
                assertEquals(1, wakeCalls)
                assertTrue(collectCalls > collectsBeforeHandoff)
                assertEquals(EasyTierEngine.FAST_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `mixed noTun and unsettled dhcp instances stay unsettled until dhcp acquires ipv4`() =
        runBlocking {
            var nowMs = 1_000L
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMs = { nowMs },
                )
            val noTunNet =
                SavedNetwork(
                    id = "proxy",
                    config = NetworkConfig(networkName = "proxy", dhcp = true, noTun = true),
                )
            val dhcpNet =
                SavedNetwork(
                    id = "dhcp",
                    config = NetworkConfig(networkName = "dhcp", dhcp = true, noTun = false),
                )
            try {
                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)
                engine.startBatch(
                    entries =
                        listOf(
                            noTunNet to "instance_name = \"proxy\"",
                            dhcpNet to "instance_name = \"dhcp\"",
                        ),
                    enableFastBootstrap = true,
                )

                // Unsettled DHCP keeps fast bootstrap active.
                assertEquals(EasyTierEngine.FAST_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

                // Once DHCP acquires a virtual IPv4, both instances are settled -> 30s background idle.
                val runningNoIp = NetworkInstanceRunningInfo(running = true)
                val runningWithIp =
                    NetworkInstanceRunningInfo(
                        running = true,
                        myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A909002L), 24)),
                    )
                engine.applyPolledInfos(
                    mapOf("proxy" to runningNoIp, "dhcp" to runningWithIp),
                    nowElapsed = 2_000L,
                )
                assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `virtual ipv4 expectation map updates on restart and clears across all stop and error paths`() =
        runBlocking {
            var failRun = false
            val bridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = if (failRun) -1 else 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String? = if (failRun) "boom" else null
                }
            val engine =
                EasyTierEngine(
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMs = { 50_000L },
                )
            val netA = SavedNetwork(id = "net-a", config = NetworkConfig(networkName = "net-a", noTun = true))
            val netB = SavedNetwork(id = "net-b", config = NetworkConfig(networkName = "net-b", dhcp = true))
            val netC = SavedNetwork(id = "net-c", config = NetworkConfig(networkName = "net-c", dhcp = false, virtualIpv4 = ""))
            val netD = SavedNetwork(id = "net-d", config = NetworkConfig(networkName = "net-d", dhcp = false, virtualIpv4 = "10.0.0.2"))
            val netE = SavedNetwork(id = "net-e", config = NetworkConfig(networkName = "net-e", noTun = true))
            try {
                engine.setForeground(false)
                engine.setLiveTelemetryActive(false)

                engine.startBatch(
                    entries =
                        listOf(
                            netA to "instance_name = \"net-a\"",
                            netB to "instance_name = \"net-b\"",
                            netC to "instance_name = \"net-c\"",
                            netD to "instance_name = \"net-d\"",
                            netE to "instance_name = \"net-e\"",
                        ),
                    enableFastBootstrap = false,
                )
                assertEquals(false, engine.trackedVirtualIpv4Expectation("net-a"))
                assertEquals(true, engine.trackedVirtualIpv4Expectation("net-b"))
                assertEquals(false, engine.trackedVirtualIpv4Expectation("net-c"))
                assertEquals(true, engine.trackedVirtualIpv4Expectation("net-d"))
                assertEquals(false, engine.trackedVirtualIpv4Expectation("net-e"))

                // Restarting net-a with noTun = false updates its expectation to true.
                engine.restart(
                    netA.copy(config = netA.config.copy(noTun = false, dhcp = true)),
                    "instance_name = \"net-a\"",
                )
                assertEquals(true, engine.trackedVirtualIpv4Expectation("net-a"))

                // stop removes entry.
                engine.stop("net-a")
                assertNull(engine.trackedVirtualIpv4Expectation("net-a"))

                // stopMany removes entries.
                engine.stopMany(listOf("net-b", "net-c"))
                assertNull(engine.trackedVirtualIpv4Expectation("net-b"))
                assertNull(engine.trackedVirtualIpv4Expectation("net-c"))

                // failInstance removes entry.
                engine.failInstance("net-d", "timeout")
                assertNull(engine.trackedVirtualIpv4Expectation("net-d"))

                // applyPolledInfos error transition removes entry.
                engine.applyPolledInfos(
                    mapOf("net-e" to NetworkInstanceRunningInfo(running = false, errorMsg = "crashed")),
                    nowElapsed = 51_000L,
                )
                assertNull(engine.trackedVirtualIpv4Expectation("net-e"))

                // start + stopAll clears map.
                engine.start(netA, "instance_name = \"net-a\"", enableFastBootstrap = false)
                assertEquals(false, engine.trackedVirtualIpv4Expectation("net-a"))
                engine.stopAll()
                assertNull(engine.trackedVirtualIpv4Expectation("net-a"))

                // Restart failure clears entry.
                engine.start(netA, "instance_name = \"net-a\"", enableFastBootstrap = false)
                assertEquals(false, engine.trackedVirtualIpv4Expectation("net-a"))
                failRun = true
                assertTrue(engine.restart(netA, "instance_name = \"net-a\"").isFailure)
                assertNull(engine.trackedVirtualIpv4Expectation("net-a"))

                // Registering without config defaults to expecting virtual IPv4 (5s converging, not 30s settled).
                failRun = false
                engine.registerRunningInstance("helper-only", NetworkInstanceRunningInfo(running = true))
                assertNull(engine.trackedVirtualIpv4Expectation("helper-only"))
                assertEquals(EasyTierEngine.BG_CONVERGING_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `trimmed android snapshot omitting all six unused fields preserves peerRoutePairs and lastRawPollJson deduplication`() {
        var nowMs = 1_000L
        var decodeCalls = 0
        val trimmedPayload =
            """
            {
              "map": {
                "mesh": {
                  "dev_name": "tun0",
                  "my_node_info": {
                    "virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24},
                    "hostname": "pixel",
                    "version": "2.6.4",
                    "stun_info": {"udp_nat_type": "FullCone", "public_ip": ["203.0.113.10"]},
                    "listeners": [{"url": "tcp://0.0.0.0:11010"}],
                    "peer_id": 100
                  },
                  "routes": [
                    {
                      "peer_id": 20,
                      "ipv4_addr": {"address": {"addr": 177246215}, "network_length": 24},
                      "next_hop_peer_id": 20,
                      "cost": 1,
                      "path_latency": 18,
                      "proxy_cidrs": ["192.168.1.0/24"],
                      "hostname": "peer-b",
                      "version": "2.6.4"
                    },
                    {
                      "peer_id": 10,
                      "ipv4_addr": {"address": {"addr": 177246211}, "network_length": 24},
                      "next_hop_peer_id": 10,
                      "cost": 1,
                      "path_latency": 9,
                      "hostname": "relay-a",
                      "version": "2.6.4",
                      "feature_flag": {"is_public_server": true}
                    }
                  ],
                  "peers": [
                    {
                      "peer_id": 20,
                      "conns": [
                        {
                          "conn_id": "conn-20",
                          "tunnel": {"tunnel_type": "udp"},
                          "stats": {"rx_bytes": "4096", "tx_bytes": "2048", "latency_us": "18000"},
                          "loss_rate": 0.0,
                          "is_closed": false
                        }
                      ]
                    }
                  ],
                  "running": true
                }
              }
            }
            """.trimIndent()

        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String = trimmedPayload

                override fun getLastError(): String? = null
            }
        val engine =
            EasyTierEngine(
                nativeBridge = bridge,
                ioDispatcher = Dispatchers.Unconfined,
                clockMs = { nowMs },
                decodeRuntimeInfos = { raw ->
                    decodeCalls++
                    RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(raw)
                },
            )
        try {
            engine.setForeground(false)
            engine.setLiveTelemetryActive(false)
            engine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))

            // First poll decodes trimmed payload and reconstructs peerRoutePairs() in Kotlin.
            engine.pollOnce()
            assertEquals(1, decodeCalls)
            val runningInfo = (engine.topologyStates.value["mesh"] as InstanceState.Running).info
            val pairs = runningInfo.peerRoutePairs()
            assertEquals(listOf(10L, 20L), pairs.map { it.route.peerId })
            assertEquals("conn-20", pairs[1].defaultConn?.connId)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            // Repeated identical trimmed payloads hit lastRawPollJson deduplication without re-decoding
            // and advance background idle backoff to 60s deep idle.
            nowMs = 31_000L
            engine.pollOnce()
            assertEquals(1, decodeCalls)
            assertEquals(EasyTierEngine.BG_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())

            nowMs = 61_000L
            engine.pollOnce()
            assertEquals(1, decodeCalls)
            assertEquals(EasyTierEngine.BG_DEEP_IDLE_POLL_INTERVAL_MS, engine.currentPollIntervalMs())
        } finally {
            engine.shutdown()
        }
    }
}
