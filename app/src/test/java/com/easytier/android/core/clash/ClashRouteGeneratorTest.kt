package com.easytier.android.core.clash

import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clash 路由片段生成器行为验证（纯 JVM，无 Android 依赖）。 */
class ClashRouteGeneratorTest {
    private fun inet(
        addr: Long,
        len: Long = 24,
    ) = Ipv4Inet(address = Ipv4Addr(addr), networkLength = len)

    @Test
    fun `generate emits socks5 proxy and ip-cidr rules`() {
        val text = ClashRouteGenerator.generate(1080, listOf("10.147.0.0/24", "192.168.5.0/24"))
        assertTrue(text.contains("type: socks5"))
        assertTrue(text.contains("server: 127.0.0.1"))
        assertTrue(text.contains("port: 1080"))
        assertTrue(text.contains("- IP-CIDR,10.147.0.0/24,${ClashRouteGenerator.PROXY_NAME},no-resolve"))
        assertTrue(text.contains("- IP-CIDR,192.168.5.0/24,${ClashRouteGenerator.PROXY_NAME},no-resolve"))
        assertTrue(text.indexOf("proxies:") < text.indexOf("rules:"))
        // rules 顺序与传入顺序一致
        assertTrue(text.indexOf("10.147.0.0/24") < text.indexOf("192.168.5.0/24"))
    }

    @Test
    fun `empty cidrs emits no fabricated rules`() {
        val text = ClashRouteGenerator.generate(7890, emptyList())
        assertTrue(text.contains("port: 7890"))
        // 未检测到网段时不得虚构任何 IP（EasyTier 默认池 10.126.126.0/24 也不允许出现）
        assertFalse(text.contains("IP-CIDR"))
        assertFalse(text.contains("10.126"))
    }

    @Test
    fun `collect from running info and saved configs dedupes and sorts`() {
        val running =
            listOf(
                NetworkInstanceRunningInfo(
                    myNodeInfo = MyNodeInfo(virtualIpv4 = inet(ip("10.147.0.3"))),
                    routes =
                        listOf(
                            Route(ipv4Addr = inet(ip("10.147.0.4"))),
                            Route(ipv4Addr = inet(ip("10.147.0.5")), proxyCidrs = listOf("192.168.5.0/24")),
                        ),
                ),
            )
        val saved =
            listOf(
                NetworkConfig(networkName = "a", dhcp = false, virtualIpv4 = "10.147.0.9", networkLength = 24),
                NetworkConfig(networkName = "b", proxyCidrs = listOf("172.16.1.77/24 -> 10.0.0.0/24")),
            )
        val cidrs = ClashRouteGenerator.collectCidrs(running, saved)
        // 主机位归零去重（10.147.0.3/4/5/9 同网段），映射写法取箭头前网段，按起始地址排序
        assertEquals(listOf("10.147.0.0/24", "172.16.1.0/24", "192.168.5.0/24"), cidrs)
    }

    @Test
    fun `dhcp saved configs contribute nothing`() {
        val cidrs =
            ClashRouteGenerator.collectCidrs(
                running = emptyList(),
                saved = listOf(NetworkConfig(networkName = "a", virtualIpv4 = "10.147.0.9")),
            )
        assertTrue(cidrs.isEmpty())
    }

    @Test
    fun `generate emits domain-suffix rules before ip-cidr`() {
        val text =
            ClashRouteGenerator.generate(
                1080,
                listOf("10.147.0.0/24"),
                listOf("et.net", "xlan"),
            )
        assertTrue(text.contains("- DOMAIN-SUFFIX,xlan,${ClashRouteGenerator.PROXY_NAME}"))
        assertTrue(text.contains("- DOMAIN-SUFFIX,et.net,${ClashRouteGenerator.PROXY_NAME}"))
        // 域名规则在网段规则之前，且不擅自加 no-resolve（域名必须交给代理解析）
        assertTrue(text.indexOf("DOMAIN-SUFFIX,et.net") < text.indexOf("IP-CIDR,10.147.0.0/24"))
        assertTrue(!text.contains("DOMAIN-SUFFIX,et.net,${ClashRouteGenerator.PROXY_NAME},no-resolve"))
    }

    @Test
    fun `generate without zones emits only ip-cidr`() {
        val text = ClashRouteGenerator.generate(1080, listOf("10.147.0.0/24"))
        assertTrue(!text.contains("DOMAIN-SUFFIX"))
    }

    @Test
    fun `collectDnsZones takes magic dns configs and respects explicit zone`() {
        val zones =
            ClashRouteGenerator.collectDnsZones(
                listOf(
                    NetworkConfig(networkName = "mesh", enableMagicDns = true), // 默认后缀 = <网络名>.et.net
                    NetworkConfig(networkName = "home", enableMagicDns = true, tldDnsZone = "xlan"),
                    NetworkConfig(networkName = "off", enableMagicDns = false),
                    NetworkConfig(networkName = "default_off"), // 未显式开启时默认关闭
                    NetworkConfig(networkName = "dup", enableMagicDns = true, tldDnsZone = "xlan"), // 去重
                    NetworkConfig(networkName = "bad name", enableMagicDns = true, tldDnsZone = ".."), // 空白后缀回退 <网络名>.et.net
                ),
            )
        assertEquals(listOf("bad-name.et.net", "mesh.et.net", "xlan"), zones)
    }

    @Test
    fun `collectDnsZones is empty when magic dns disabled everywhere`() {
        assertTrue(
            ClashRouteGenerator
                .collectDnsZones(
                    listOf(NetworkConfig(networkName = "a", enableMagicDns = false)),
                ).isEmpty(),
        )
    }

    @Test
    fun `parseNormalizedCidr handles host bits and mapped syntax`() {
        assertEquals("10.147.0.0/24", ClashRouteGenerator.parseNormalizedCidr("10.147.0.3/24")?.format())
        assertEquals("172.16.1.0/24", ClashRouteGenerator.parseNormalizedCidr("172.16.1.77/24 -> 10.0.0.0/24")?.format())
        assertEquals("10.0.0.0/8", ClashRouteGenerator.parseNormalizedCidr("10.255.255.255/8")?.format())
        assertEquals("0.0.0.0/0", ClashRouteGenerator.parseNormalizedCidr("1.2.3.4/0")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("not-a-cidr")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("10.0.0.0/33")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("256.1.1.1/24")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("10.147.0.3")?.format())
    }

    @Test
    fun `cidrs sorted by start address then length`() {
        val cidrs =
            ClashRouteGenerator.collectCidrs(
                running = emptyList(),
                saved =
                    listOf(
                        NetworkConfig(networkName = "a", proxyCidrs = listOf("192.168.0.0/16", "192.168.0.0/24")),
                        NetworkConfig(networkName = "b", proxyCidrs = listOf("10.0.0.0/8")),
                    ),
            )
        assertEquals(listOf("10.0.0.0/8", "192.168.0.0/16", "192.168.0.0/24"), cidrs)
    }

    @Test
    fun `parseIpv4 validates trimmed valid boundaries and rejects malformed inputs`() {
        assertEquals(0L, ClashRouteGenerator.parseIpv4("0.0.0.0"))
        assertEquals(0xFFFFFFFFL, ClashRouteGenerator.parseIpv4("  255.255.255.255\t"))
        assertEquals(0xC0A8010AL, ClashRouteGenerator.parseIpv4(" 192.168.1.10 "))
        assertEquals(0x0A000001L, ClashRouteGenerator.parseIpv4("10.0.0.1"))

        assertNull(ClashRouteGenerator.parseIpv4(""))
        assertNull(ClashRouteGenerator.parseIpv4("   "))
        assertNull(ClashRouteGenerator.parseIpv4("10.0.0"))
        assertNull(ClashRouteGenerator.parseIpv4("10.0.0.1.2"))
        assertNull(ClashRouteGenerator.parseIpv4(".10.0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("10..0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("10.0.0."))
        assertNull(ClashRouteGenerator.parseIpv4("256.0.0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("-1.0.0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("10. 0.0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("10.a.0.1"))
        assertNull(ClashRouteGenerator.parseIpv4("99999999999999999999.0.0.1"))

        assertEquals("192.168.1.0/24", ClashRouteGenerator.parseNormalizedCidr("  192.168.1.42 /24 ")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("192.168.1.1.1/24")?.format())
        assertNull(ClashRouteGenerator.parseNormalizedCidr("192.168..1/24")?.format())
    }

    @Test
    fun `collectCidrs drops default split-default and reserved remote peer proxyCidrs`() {
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet(ip("10.144.144.2"), 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet(ip("10.144.144.5"), 24),
                            proxyCidrs =
                                listOf(
                                    "0.0.0.0/0",
                                    "0.0.0.0/1",
                                    "128.0.0.0/1",
                                    "0.0.0.0/8",
                                    "127.0.0.0/8",
                                    "127.0.0.1/32",
                                    "169.254.0.0/16",
                                    "224.0.0.0/4",
                                    "240.0.0.0/4",
                                    "192.168.1.0/24->0.0.0.0/0",
                                    "192.168.1.0/24->10.20.30.7/24",
                                    "192.168.50.0/24",
                                ),
                        ),
                    ),
            )
        val cidrs =
            ClashRouteGenerator.collectCidrs(
                running = listOf(info),
                saved = listOf(NetworkConfig(networkName = "shared-mesh")),
            )
        assertEquals(
            listOf("10.20.30.0/24", "10.144.144.0/24", "192.168.50.0/24"),
            cidrs,
        )
    }

    @Test
    fun `buildDirectRules emits IP-CIDR and DOMAIN rules for valid peers`() {
        val saved =
            listOf(
                NetworkConfig(
                    networkName = "manual",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls =
                        listOf(
                            "tcp://203.0.113.10:11010",
                            "wss://user:pass@relay-1.example.com:443/ws?k=v#frag",
                            "udp://203.0.113.10:11011",
                        ),
                ),
                NetworkConfig(
                    networkName = "public",
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = "tcp://public.easytier.cn:11010",
                ),
                NetworkConfig(
                    networkName = "standalone",
                    networkingMethod = NetworkingMethod.Standalone,
                    peerUrls = listOf("tcp://ignored.example.com:11010"),
                ),
            )
        val rules = ClashRouteGenerator.buildDirectRules(saved)
        assertEquals(
            listOf(
                "IP-CIDR,203.0.113.10/32,DIRECT,no-resolve",
                "DOMAIN,public.easytier.cn,DIRECT",
                "DOMAIN,relay-1.example.com,DIRECT",
            ).joinToString("\n"),
            rules,
        )
    }

    @Test
    fun `extractHost accepts valid IPv4 and RFC 1123 hostnames and rejects malformed inputs`() {
        assertEquals("203.0.113.10", ClashRouteGenerator.extractHost("tcp://203.0.113.10:11010"))
        assertEquals("peer.example", ClashRouteGenerator.extractHost("tcp://peer.example:11010"))
        assertEquals("peer-1.example.com", ClashRouteGenerator.extractHost("ws://user:pass@peer-1.example.com/path#f"))
        assertEquals("Public.EasyTier.CN", ClashRouteGenerator.extractHost("tcp://Public.EasyTier.CN:11010"))
        assertEquals("localhost", ClashRouteGenerator.extractHost("tcp://localhost"))

        // Wildcard, IPv6, empty/trailing dots, invalid labels, invalid ports
        assertNull(ClashRouteGenerator.extractHost("tcp://0.0.0.0:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://[::1]:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://[2001:db8::1]:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example.:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://.peer.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://a..b:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://-bad.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://bad-.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://256.0.0.1:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example:0"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example:70000"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example:11010,DIRECT"))
        assertNull(ClashRouteGenerator.extractHost("tcp://${"a".repeat(64)}.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://${List(5) { "a".repeat(50) }.joinToString(".")}:11010"))

        // Control chars, newlines, commas, spaces, YAML syntax chars
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example,DIRECT\nDOMAIN-SUFFIX,marker.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example\r\nDOMAIN-SUFFIX,marker.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example,DIRECT:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer example.com:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer.example :11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer\"quote.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer'quote.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer{yaml}.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer[yaml].example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://peer*star.example:11010"))
        assertNull(ClashRouteGenerator.extractHost("tcp://user\npass@peer.example:11010"))
    }

    @Test
    fun `buildDirectRules returns empty string when all peer URIs are invalid`() {
        val saved =
            listOf(
                NetworkConfig(
                    networkName = "bad",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls =
                        listOf(
                            "tcp://0.0.0.0:11010",
                            "tcp://[::1]:11010",
                            "tcp://a..b:11010",
                            "tcp://peer.example,DIRECT\nDOMAIN-SUFFIX,evil.example:11010",
                        ),
                ),
            )
        assertEquals("", ClashRouteGenerator.buildDirectRules(saved))
    }

    @Test
    fun `buildDirectRules rejects injected multiline rules from imported toml`() {
        val manualToml =
            "instance_name = \"mesh\"\n\n[[peer]]\n" +
                "uri = \"tcp://peer.example,DIRECT\\nDOMAIN-SUFFIX,marker.example:11010\"\n"
        val cfg = TomlImporter.parse(manualToml).getOrThrow()
        val rules = ClashRouteGenerator.buildDirectRules(listOf(cfg))
        assertFalse(rules.contains("\n"))
        assertFalse(rules.contains("marker.example"))
        assertEquals("", rules)

        val publicSpoofToml =
            "instance_name = \"mesh\"\n\n[[peer]]\n" +
                "uri = \"tcp://peer.example,DIRECT\\nDOMAIN-SUFFIX,x.public.easytier.cn:11010\"\n"
        val spoofCfg = TomlImporter.parse(publicSpoofToml).getOrThrow()
        assertEquals(NetworkingMethod.Manual, spoofCfg.networkingMethod)
        assertEquals("", ClashRouteGenerator.buildDirectRules(listOf(spoofCfg)))
    }

    @Test
    fun `single-pass collectCidrs preserves exact deduplication host-bit masking and unsigned sort order`() {
        val running =
            listOf(
                NetworkInstanceRunningInfo(
                    myNodeInfo = MyNodeInfo(virtualIpv4 = inet(ip("192.168.10.42"), 24)),
                    routes =
                        listOf(
                            Route(
                                ipv4Addr = inet(ip("192.168.10.99"), 24),
                                proxyCidrs =
                                    listOf(
                                        "224.0.0.5/24",
                                        "10.0.0.1/32",
                                        "10.0.0.254/24",
                                        "10.0.0.12/16 -> 172.16.0.0/16",
                                        "invalid/cidr",
                                    ),
                            ),
                            Route(
                                ipv4Addr = inet(ip("10.0.0.77"), 24),
                                proxyCidrs = listOf("1.2.3.4/0"),
                            ),
                        ),
                ),
            )
        val saved =
            listOf(
                NetworkConfig(
                    networkName = "net1",
                    dhcp = false,
                    virtualIpv4 = "192.168.10.1",
                    networkLength = 24,
                    proxyCidrs =
                        listOf(
                            "224.0.0.1/24",
                            "10.0.0.1/32",
                            "172.16.0.9/16",
                            "255.255.255.255/32",
                            "10.0.0.5/8",
                        ),
                ),
            )
        assertEquals(
            listOf(
                "10.0.0.0/8",
                "10.0.0.0/24",
                "10.0.0.1/32",
                "172.16.0.0/16",
                "192.168.10.0/24",
                "224.0.0.0/24",
                "255.255.255.255/32",
            ),
            ClashRouteGenerator.collectCidrs(running, saved),
        )
    }

    private fun ip(dotted: String): Long {
        val parts = dotted.split('.').map { it.toLong() }
        return (parts[0] shl 24) or (parts[1] shl 16) or (parts[2] shl 8) or parts[3]
    }
}
