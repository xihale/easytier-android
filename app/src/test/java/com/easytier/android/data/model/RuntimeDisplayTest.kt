package com.easytier.android.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 公网 IP 过滤与监听标签分组的纯函数测试。 */
class RuntimeDisplayTest {
    @Test
    fun `local addresses are filtered from public ips`() {
        val stun = StunInfo(publicIp = listOf("::1", "127.0.0.1", "192.168.1.5", "10.0.0.2", "203.0.113.10"))
        assertEquals(listOf("203.0.113.10"), stun.publicIps())
    }

    @Test
    fun `ipv6 local and ula addresses are filtered`() {
        val stun =
            StunInfo(
                publicIp =
                    listOf(
                        "::1",
                        "fe80::1%wlan0",
                        "fd00::1",
                        "fc00::2",
                        "169.254.1.1",
                        "172.16.0.1",
                        "2001:db8::1",
                    ),
            )
        assertEquals(listOf("2001:db8::1"), stun.publicIps())
    }

    @Test
    fun `empty public ips stay empty`() {
        assertTrue(StunInfo(publicIp = listOf("", "  ")).publicIps().isEmpty())
    }

    @Test
    fun `isLocalAddress covers rfc1918 and special ranges`() {
        assertTrue(isLocalAddress("::1"))
        assertTrue(isLocalAddress("localhost"))
        assertTrue(isLocalAddress("127.0.0.1"))
        assertTrue(isLocalAddress("10.1.2.3"))
        assertTrue(isLocalAddress("172.16.0.1"))
        assertTrue(isLocalAddress("172.31.255.255"))
        assertTrue(isLocalAddress("192.168.0.1"))
        assertTrue(isLocalAddress("169.254.100.1"))
        assertTrue(isLocalAddress("fe80::abcd"))
        assertTrue(isLocalAddress("fdab::1"))
        assertFalse(isLocalAddress("8.8.8.8"))
        assertFalse(isLocalAddress("172.32.0.1")) // 172.32 不在私有段
        assertFalse(isLocalAddress("2402:9400::1"))
    }

    @Test
    fun `ipv6 link-local covers full fe80 to febf range (rfc4291)`() {
        // fe80::/10 = fe80:: ~ febf::：第二字节任意十六进制都算链路本地
        assertTrue(isLocalAddress("fe80::1"))
        assertTrue(isLocalAddress("fe90::abcd"))
        assertTrue(isLocalAddress("fea0::abcd"))
        assertTrue(isLocalAddress("febf::1"))
        // febf 是边界；febf 之后的 fec0 系 site-local，不在此段
        assertFalse(isLocalAddress("fec0::1"))
        // 缩写形式 0fe8:: 展开后不是 fe80::/10，且第三位非 fe8/fe9/fea/feb 前缀
        assertFalse(isLocalAddress("2001:db8::1"))
    }

    @Test
    fun `unknown nat variant decodes to unknown instead of crashing`() {
        // 上游新增 NAT 枚举变体时，旧版 App 的 JSON 解码必须兜底为 Unknown
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(NatType.Unknown, json.decodeFromString<NatType>("\"BrandNewFutureNatVariant\""))
        // 已知变体大小写不敏感匹配
        assertEquals(NatType.FullCone, json.decodeFromString<NatType>("\"FullCone\""))
    }

    @Test
    fun `natTypeSerializer decodes all 10 variants case-insensitively and maps unknown to unknown`() {
        assertEquals(10, NatType.entries.size)
        for (variant in NatType.entries) {
            assertEquals(variant, RuntimeJson.json.decodeFromString<NatType>("\"${variant.name}\""))
            assertEquals(variant, RuntimeJson.json.decodeFromString<NatType>("\"${variant.name.lowercase()}\""))
            assertEquals(variant, RuntimeJson.json.decodeFromString<NatType>("\"${variant.name.uppercase()}\""))
        }
        assertEquals(NatType.Unknown, RuntimeJson.json.decodeFromString<NatType>("\"\""))
        assertEquals(NatType.Unknown, RuntimeJson.json.decodeFromString<NatType>("\"FutureNatType\""))
    }

    @Test
    fun `peerConnStats decodes strings numbers empty and malformed inputs leniently`() {
        val strictJson = Json { ignoreUnknownKeys = true }
        for (json in listOf(RuntimeJson.json, strictJson)) {
            val fromStrings =
                json.decodeFromString<PeerConnStats>(
                    """{"rx_bytes":"1048576","tx_bytes":"2097152","latency_us":"18500"}""",
                )
            assertEquals(1_048_576L, fromStrings.rxBytesLong)
            assertEquals(2_097_152L, fromStrings.txBytesLong)
            assertEquals(18L, fromStrings.latencyMs)

            val fromNumbers =
                json.decodeFromString<PeerConnStats>(
                    """{"rx_bytes":4096,"tx_bytes":8192,"latency_us":42999}""",
                )
            assertEquals(4096L, fromNumbers.rxBytesLong)
            assertEquals(8192L, fromNumbers.txBytesLong)
            assertEquals(42L, fromNumbers.latencyMs)

            val fromEmpty =
                json.decodeFromString<PeerConnStats>(
                    """{"rx_bytes":"","tx_bytes":"   ","latency_us":""}""",
                )
            assertEquals(0L, fromEmpty.rxBytesLong)
            assertEquals(0L, fromEmpty.txBytesLong)
            assertEquals(0L, fromEmpty.latencyMs)

            val fromInvalid =
                json.decodeFromString<PeerConnStats>(
                    """{"rx_bytes":"abc","tx_bytes":"12.34","latency_us":"NaN"}""",
                )
            assertEquals(0L, fromInvalid.rxBytesLong)
            assertEquals(0L, fromInvalid.txBytesLong)
            assertEquals(0L, fromInvalid.latencyMs)

            val fromMissing = json.decodeFromString<PeerConnStats>("""{}""")
            assertEquals(0L, fromMissing.rxBytesLong)
            assertEquals(0L, fromMissing.txBytesLong)
            assertEquals(0L, fromMissing.latencyMs)
        }
    }

    @Test
    fun `ipv4Addr toDottedString formats zero max and high-bit octets`() {
        assertEquals("0.0.0.0", Ipv4Addr(0L).toDottedString())
        assertEquals("255.255.255.255", Ipv4Addr(0xFFFFFFFFL).toDottedString())
        assertEquals("192.168.1.254", Ipv4Addr(0xC0A801FEL).toDottedString())
        assertEquals("128.0.0.1", Ipv4Addr(0x80000001L).toDottedString())
        assertEquals("10.147.0.3", Ipv4Addr(0x0A930003L).toDottedString())
    }

    @Test
    fun `runtimeJson ignores unread wire keys while decoding retained fields`() {
        val raw =
            """
            {
              "dev_name": "et0",
              "running": true,
              "my_node_info": {
                "hostname": "pixel",
                "peer_id": 100,
                "stun_info": {
                  "udp_nat_type": "FullCone",
                  "tcp_nat_type": "Symmetric",
                  "public_ip": ["203.0.113.10"]
                }
              },
              "routes": [
                {
                  "peer_id": 200,
                  "hostname": "relay",
                  "stun_info": {
                    "udp_nat_type": "OpenInternet",
                    "tcp_nat_type": "PortRestricted",
                    "public_ip": ["198.51.100.2"]
                  },
                  "feature_flag": {
                    "is_public_server": true,
                    "avoid_relay_data": true
                  }
                }
              ],
              "peers": [
                {
                  "peer_id": 200,
                  "conns": [
                    {
                      "conn_id": "conn-1",
                      "features": ["kcp", "quic"],
                      "tunnel": {
                        "tunnel_type": "udp"
                      },
                      "stats": {
                        "rx_bytes": "1024",
                        "tx_bytes": "2048",
                        "latency_us": "15000"
                      },
                      "loss_rate": 0.05,
                      "is_client": true,
                      "is_closed": false
                    }
                  ]
                }
              ]
            }
            """.trimIndent()

        val decoded = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfo>(raw)

        assertEquals("et0", decoded.devName)
        assertTrue(decoded.running)
        assertEquals(NatType.FullCone, decoded.myNodeInfo?.stunInfo?.udpNatType)
        assertEquals(listOf("203.0.113.10"), decoded.myNodeInfo?.stunInfo?.publicIp)
        assertEquals(1, decoded.routes.size)
        assertTrue(decoded.routes.first().isPublicServer)
        assertEquals(
            NatType.OpenInternet,
            decoded.routes
                .first()
                .stunInfo
                ?.udpNatType,
        )
        val conn =
            decoded.peers
                .single()
                .conns
                .single()
        assertEquals("conn-1", conn.connId)
        assertEquals("udp", conn.tunnel?.tunnelType)
        assertEquals(1024L, conn.stats?.rxBytesLong)
        assertEquals(2048L, conn.stats?.txBytesLong)
        assertEquals(15L, conn.stats?.latencyMs)
        assertEquals(0.05f, conn.lossRate)
        assertFalse(conn.isClosed)
    }

    @Test
    fun `payloads differing only in ignored wire keys decode to equal running info`() {
        fun buildPayload(
            tcpNatType: String,
            avoidRelayData: Boolean,
            featuresJson: String,
            isClient: Boolean,
        ): String =
            """
            {
              "dev_name": "et0",
              "running": true,
              "my_node_info": {
                "hostname": "pixel",
                "peer_id": 100,
                "stun_info": {
                  "udp_nat_type": "Restricted",
                  "tcp_nat_type": "$tcpNatType",
                  "public_ip": ["203.0.113.10"]
                }
              },
              "routes": [
                {
                  "peer_id": 200,
                  "hostname": "node-a",
                  "stun_info": {
                    "udp_nat_type": "FullCone",
                    "tcp_nat_type": "$tcpNatType",
                    "public_ip": ["198.51.100.2"]
                  },
                  "feature_flag": {
                    "is_public_server": false,
                    "avoid_relay_data": $avoidRelayData
                  }
                }
              ],
              "peers": [
                {
                  "peer_id": 200,
                  "conns": [
                    {
                      "conn_id": "conn-1",
                      "features": $featuresJson,
                      "tunnel": {
                        "tunnel_type": "tcp"
                      },
                      "stats": {
                        "rx_bytes": "512",
                        "tx_bytes": "1024",
                        "latency_us": "20000"
                      },
                      "loss_rate": 0.0,
                      "is_client": $isClient,
                      "is_closed": false
                    }
                  ]
                }
              ]
            }
            """.trimIndent()

        val first =
            RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfo>(
                buildPayload(
                    tcpNatType = "FullCone",
                    avoidRelayData = false,
                    featuresJson = """["kcp"]""",
                    isClient = false,
                ),
            )
        val second =
            RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfo>(
                buildPayload(
                    tcpNatType = "Symmetric",
                    avoidRelayData = true,
                    featuresJson = """["quic","ws"]""",
                    isClient = true,
                ),
            )

        assertEquals(first, second)
    }

    @Test
    fun `trimmed android snapshot omitting all six discarded fields decodes identically and preserves peerRoutePairs`() {
        val trimmedJson =
            """
            {
              "dev_name": "tun0",
              "running": true,
              "my_node_info": {
                "virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24},
                "hostname": "pixel",
                "version": "2.6.4",
                "stun_info": {
                  "udp_nat_type": "FullCone",
                  "public_ip": ["203.0.113.10"]
                },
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
              ]
            }
            """.trimIndent()

        val fullJsonWithSixDiscardedFields =
            """
            {
              "dev_name": "tun0",
              "running": true,
              "my_node_info": {
                "virtual_ipv4": {"address": {"addr": 177246210}, "network_length": 24},
                "hostname": "pixel",
                "version": "2.6.4",
                "ips": {
                  "public_ipv4": {"addr": 3405803786},
                  "interface_ipv4s": [{"addr": 3232235778}]
                },
                "stun_info": {
                  "udp_nat_type": "FullCone",
                  "public_ip": ["203.0.113.10"]
                },
                "listeners": [{"url": "tcp://0.0.0.0:11010"}],
                "peer_id": 100
              },
              "events": ["{\"time\":\"2026-12-28T00:00:00Z\",\"event\":\"PeerAdded\"}"],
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
                  "default_conn_id": {"part1": 1, "part2": 2, "part3": 3, "part4": 4},
                  "directly_connected_conns": [{"part1": 1, "part2": 2, "part3": 3, "part4": 4}],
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
              "peer_route_pairs": [
                {"route": {"peer_id": 20}, "peer": {"peer_id": 20, "conns": []}}
              ],
              "foreign_network_summary": {
                "info_map": {"20": {"peer_id": 20, "network_count": 1, "peer_count": 3}}
              }
            }
            """.trimIndent()

        val trimmed = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfo>(trimmedJson)
        val full = RuntimeJson.json.decodeFromString<NetworkInstanceRunningInfo>(fullJsonWithSixDiscardedFields)

        assertEquals(full, trimmed)
        val pairs = trimmed.peerRoutePairs()
        assertEquals(full.peerRoutePairs(), pairs)
        assertEquals(listOf(10L, 20L), pairs.map { it.route.peerId })
        assertTrue(pairs[0].route.isPublicServer)
        assertEquals(null, pairs[0].peer)
        assertEquals("conn-20", pairs[1].defaultConn?.connId)
        assertEquals(4096L, pairs[1].defaultConn?.stats?.rxBytesLong)
    }
}

class PeerLatencyBadgeTest {
    @Test
    fun `unmeasured latency shows connecting`() {
        // EasyTier 用 1000ms（1000000us）表示未测得
        assertEquals(
            PeerLatencyBadge(true, null, LatencyTier.NEUTRAL),
            peerLatencyBadge(connLatencyMs = 1000, pathLatency = 0),
        )
        // 0ms 同样视为未测得
        assertEquals(
            PeerLatencyBadge(true, null, LatencyTier.NEUTRAL),
            peerLatencyBadge(connLatencyMs = 0, pathLatency = 0),
        )
        // 无直连隧道且无路径延迟
        assertEquals(
            PeerLatencyBadge(true, null, LatencyTier.NEUTRAL),
            peerLatencyBadge(connLatencyMs = null, pathLatency = 0),
        )
    }

    @Test
    fun `measured latency falls back to path latency when unmeasured`() {
        val badge = peerLatencyBadge(connLatencyMs = 1500, pathLatency = 42)
        assertEquals(PeerLatencyBadge(false, 42L, LatencyTier.GOOD), badge)
    }

    @Test
    fun `measured latency tiers by threshold`() {
        assertEquals(LatencyTier.GOOD, peerLatencyBadge(1, 0).tier)
        assertEquals(LatencyTier.GOOD, peerLatencyBadge(79, 0).tier)
        assertEquals(LatencyTier.FAIR, peerLatencyBadge(80, 0).tier)
        assertEquals(LatencyTier.FAIR, peerLatencyBadge(199, 0).tier)
        assertEquals(LatencyTier.BAD, peerLatencyBadge(200, 0).tier)
        assertEquals(123L, peerLatencyBadge(123, 999).latencyMs)
    }

    @Test
    fun `path latency is not shown as connecting when positive`() {
        // 纯中转：无直连隧道但有路径延迟，应显示路径延迟而非「连接中」
        val badge = peerLatencyBadge(connLatencyMs = null, pathLatency = 250)
        assertEquals(PeerLatencyBadge(false, 250L, LatencyTier.BAD), badge)
    }
}
