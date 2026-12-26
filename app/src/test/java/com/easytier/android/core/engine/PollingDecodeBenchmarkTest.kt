package com.easytier.android.core.engine

import com.easytier.android.data.model.NatType
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkInstanceRunningInfoMap
import com.easytier.android.data.model.RuntimeJson
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Repeatable JVM benchmark comparing baseline poll deserialization/parsing against
 * the optimized path across 1,000 poll ticks on a 50-peer snapshot.
 */
class PollingDecodeBenchmarkTest {
    private object BaselineNatTypeSerializer : KSerializer<NatType> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("BaselineNatType", PrimitiveKind.STRING)

        override fun serialize(
            encoder: Encoder,
            value: NatType,
        ) = encoder.encodeString(value.name)

        override fun deserialize(decoder: Decoder): NatType {
            val raw = decoder.decodeString()
            return NatType.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: NatType.Unknown
        }
    }

    @Serializable
    private data class BaselineStunInfo(
        @Serializable(with = BaselineNatTypeSerializer::class)
        @SerialName("udp_nat_type")
        val udpNatType: NatType = NatType.Unknown,
        @Serializable(with = BaselineNatTypeSerializer::class)
        @SerialName("tcp_nat_type")
        val tcpNatType: NatType = NatType.Unknown,
        @SerialName("public_ip") val publicIp: List<String> = emptyList(),
    )

    @Serializable
    private data class BaselineMyNodeInfo(
        val hostname: String = "",
        val version: String = "",
        @SerialName("stun_info") val stunInfo: BaselineStunInfo? = null,
        @SerialName("peer_id") val peerId: Long = 0,
    )

    @Serializable
    private data class BaselineRoute(
        @SerialName("peer_id") val peerId: Long = 0,
        @SerialName("next_hop_peer_id") val nextHopPeerId: Long = 0,
        val cost: Long = 0,
        @SerialName("path_latency") val pathLatency: Long = 0,
        val hostname: String = "",
        @SerialName("stun_info") val stunInfo: BaselineStunInfo? = null,
    )

    @Serializable
    private data class BaselinePeerConnStats(
        @SerialName("rx_bytes") val rxBytes: String = "0",
        @SerialName("tx_bytes") val txBytes: String = "0",
        @SerialName("latency_us") val latencyUs: String = "0",
    ) {
        val rxBytesLong: Long get() = rxBytes.toLongOrNull() ?: 0L
        val txBytesLong: Long get() = txBytes.toLongOrNull() ?: 0L
        val latencyMs: Long get() = (latencyUs.toLongOrNull() ?: 0L) / 1000L
    }

    @Serializable
    private data class BaselinePeerConnInfo(
        @SerialName("conn_id") val connId: String = "",
        val stats: BaselinePeerConnStats? = null,
    )

    @Serializable
    private data class BaselinePeerInfo(
        @SerialName("peer_id") val peerId: Long = 0,
        val conns: List<BaselinePeerConnInfo> = emptyList(),
    )

    @Serializable
    private data class BaselineRunningInfo(
        @SerialName("dev_name") val devName: String = "",
        @SerialName("my_node_info") val myNodeInfo: BaselineMyNodeInfo? = null,
        val routes: List<BaselineRoute> = emptyList(),
        val peers: List<BaselinePeerInfo> = emptyList(),
        val running: Boolean = false,
    )

    @Serializable
    private data class BaselineRunningInfoMap(
        val map: Map<String, BaselineRunningInfo> = emptyMap(),
    )

    private fun buildFiftyPeerSnapshotJson(): String {
        val natNames = NatType.entries.map { it.name }
        val routesJson =
            (1..50).joinToString(",") { i ->
                val udpNat = natNames[i % natNames.size]
                val tcpNat = natNames[(i + 3) % natNames.size]
                """
                {
                  "peer_id": $i,
                  "next_hop_peer_id": $i,
                  "cost": 1,
                  "path_latency": ${10 + (i % 40)},
                  "hostname": "peer-$i",
                  "stun_info": {
                    "udp_nat_type": "$udpNat",
                    "tcp_nat_type": "$tcpNat",
                    "public_ip": ["203.0.113.${i % 250}"]
                  }
                }
                """.trimIndent()
            }
        val peersJson =
            (1..50).joinToString(",") { i ->
                """
                {
                  "peer_id": $i,
                  "conns": [
                    {
                      "conn_id": "conn-$i",
                      "stats": {
                        "rx_bytes": "${1_000_000L + i * 1024L}",
                        "tx_bytes": "${500_000L + i * 512L}",
                        "latency_us": "${15_000L + i * 500L}"
                      }
                    }
                  ]
                }
                """.trimIndent()
            }
        return """
            {
              "map": {
                "mesh": {
                  "dev_name": "tun0",
                  "my_node_info": {
                    "virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24},
                    "hostname": "pixel",
                    "version": "2.3.1",
                    "stun_info": {
                      "udp_nat_type": "SymmetricEasyDec",
                      "tcp_nat_type": "PortRestricted",
                      "public_ip": ["198.51.100.1"]
                    },
                    "peer_id": 999
                  },
                  "routes": [$routesJson],
                  "peers": [$peersJson],
                  "running": true
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `benchmark 1000 poll ticks on 50-peer snapshot confirms speedup`() {
        val snapshot = buildFiftyPeerSnapshotJson()
        val ticks = 1_000

        // Warmup JIT
        repeat(100) {
            val base = RuntimeJson.json.decodeFromString<BaselineRunningInfoMap>(snapshot)
            val opt = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(snapshot)
            assertEquals(
                50,
                base.map
                    .getValue("mesh")
                    .peers.size,
            )
            assertEquals(
                50,
                opt.map
                    .getValue("mesh")
                    .peers.size,
            )
        }

        // 1. Baseline: decode every tick + linear NatType scan + string re-parse on engine + UI reads
        var baselineChecksum = 0L
        val baselineStartNs = System.nanoTime()
        repeat(ticks) {
            val parsed = RuntimeJson.json.decodeFromString<BaselineRunningInfoMap>(snapshot)
            val info = parsed.map.getValue("mesh")
            // Simulate EasyTierEngine.applyPolledInfos() + StatusScreen.projectStatusUiState() reads
            for (peer in info.peers) {
                for (conn in peer.conns) {
                    val s = conn.stats ?: continue
                    baselineChecksum += s.rxBytesLong + s.txBytesLong
                    baselineChecksum += s.rxBytesLong + s.txBytesLong + s.latencyMs
                }
            }
        }
        val baselineNs = System.nanoTime() - baselineStartNs

        // 2. Post-fix (changing payload): direct Long decode + map NatType lookup + zero-parse reads
        var optimizedDecodeChecksum = 0L
        val optimizedDecodeStartNs = System.nanoTime()
        repeat(ticks) {
            val parsed = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfoMap>(snapshot)
            val info = parsed.map.getValue("mesh")
            for (peer in info.peers) {
                for (conn in peer.conns) {
                    val s = conn.stats ?: continue
                    optimizedDecodeChecksum += s.rxBytesLong + s.txBytesLong
                    optimizedDecodeChecksum += s.rxBytesLong + s.txBytesLong + s.latencyMs
                }
            }
        }
        val optimizedDecodeNs = System.nanoTime() - optimizedDecodeStartNs

        // 3. Post-fix (unchanged payload): EasyTierEngine.pollOnce() raw JSON cache
        var decodeCalls = 0
        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = snapshot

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
        val cachedPollNs: Long
        try {
            engine.setForeground(true)
            engine.setLiveTelemetryActive(true)
            engine.registerRunningInstance("mesh", NetworkInstanceRunningInfo(running = true))
            val startNs = System.nanoTime()
            repeat(ticks) {
                engine.pollOnce()
            }
            cachedPollNs = System.nanoTime() - startNs
        } finally {
            engine.shutdown()
        }

        assertEquals(baselineChecksum, optimizedDecodeChecksum)
        assertEquals(1, decodeCalls)
        assertTrue(
            "Expected cached poll (${cachedPollNs}ns) to be faster than baseline (${baselineNs}ns)",
            cachedPollNs < baselineNs,
        )
        println(
            "BENCHMARK 50-peer x $ticks ticks: " +
                "baseline=${baselineNs / 1_000_000.0}ms, " +
                "optimizedDecode=${optimizedDecodeNs / 1_000_000.0}ms, " +
                "cachedPoll=${cachedPollNs / 1_000_000.0}ms (decodeCalls=$decodeCalls)",
        )
    }
}
