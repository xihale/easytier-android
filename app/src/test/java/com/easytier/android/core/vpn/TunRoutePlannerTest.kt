package com.easytier.android.core.vpn

import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.clash.ParsedCidr
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.RuntimeJson
import com.easytier.android.data.store.SplitTunnelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunRoutePlannerTest {
    private fun inet(
        dotted: String,
        len: Long = 24,
    ): Ipv4Inet {
        val parts = dotted.split('.').map { it.toLong() }
        val addr = (parts[0] shl 24) or (parts[1] shl 16) or (parts[2] shl 8) or parts[3]
        return Ipv4Inet(address = Ipv4Addr(addr), networkLength = len)
    }

    private fun parsed(cidr: String): ParsedCidr = ClashRouteGenerator.parseNormalizedCidr(cidr)!!

    private fun List<ParsedCidr>.formatted(): List<String> = map { it.format() }

    @Test
    fun `returns null when virtual ip is not yet assigned or noTun is enabled`() {
        val cfg = NetworkConfig(networkName = "mesh")
        assertNull(TunRoutePlanner.plan("mesh", cfg, NetworkInstanceRunningInfo()))

        val noTunCfg = NetworkConfig(networkName = "mesh", noTun = true)
        val infoWithIp =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2")),
            )
        assertNull(TunRoutePlanner.plan("mesh", noTunCfg, infoWithIp))
    }

    @Test
    fun `normalizes host bits and extracts mapped cidr for remote subnet proxies`() {
        val cfg = NetworkConfig(networkName = "home", mtu = 1420, enableMagicDns = true)
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.144.144.5", 24),
                            proxyCidrs =
                                listOf(
                                    "192.168.50.9/24",
                                    "192.168.1.0/24->10.20.30.7/24",
                                    "invalid-cidr",
                                ),
                        ),
                        Route(
                            peerId = 3,
                            ipv4Addr = inet("10.199.0.8", 24),
                        ),
                    ),
            )
        val spec = TunRoutePlanner.plan("home", cfg, info)!!
        assertEquals("10.144.144.2/24", spec.ipv4Cidr)
        assertEquals(
            listOf("10.20.30.0/24", "10.144.144.0/24", "10.199.0.0/24", "192.168.50.0/24"),
            spec.routes.formatted(),
        )
        assertEquals(1420, spec.mtu)
        assertEquals(true, spec.magicDns)
        assertEquals("home.et.net", spec.dnsZone)
    }

    @Test
    fun `traffic counter changes do not alter TunSpec equality`() {
        val cfg = NetworkConfig(networkName = "mesh")
        val base =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes = listOf(Route(peerId = 2, proxyCidrs = listOf("172.16.0.0/16"))),
                peers =
                    listOf(
                        PeerInfo(
                            peerId = 2,
                            conns = listOf(PeerConnInfo(stats = PeerConnStats("100", "200", "5000"))),
                        ),
                    ),
            )
        val later =
            base.copy(
                peers =
                    listOf(
                        PeerInfo(
                            peerId = 2,
                            conns = listOf(PeerConnInfo(stats = PeerConnStats("999999", "888888", "8000"), lossRate = 0.02f)),
                        ),
                    ),
            )
        assertEquals(
            TunRoutePlanner.plan("mesh", cfg, base),
            TunRoutePlanner.plan("mesh", cfg, later),
        )

        val dhcpChanged =
            base.copy(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.9", 24)),
            )
        assertNotEquals(
            TunRoutePlanner.plan("mesh", cfg, base),
            TunRoutePlanner.plan("mesh", cfg, dhcpChanged),
        )
    }

    @Test
    fun `clamps out of range mtu safely and respects manual routes`() {
        val cfg =
            NetworkConfig(
                networkName = "manual",
                mtu = 9000,
                enableMagicDns = false,
                enableManualRoutes = true,
                routes = listOf("10.88.1.5/24"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.0.2", 24)),
                routes = listOf(Route(peerId = 2, proxyCidrs = listOf("192.168.99.0/24"))),
            )
        val spec = TunRoutePlanner.plan("manual", cfg, info)!!
        assertEquals(TunRoutePlanner.MAX_MTU, spec.mtu)
        assertEquals(false, spec.magicDns)
        assertNull(spec.dnsZone)
        assertEquals(listOf("10.88.1.0/24", "10.144.0.0/24"), spec.routes.formatted())
    }

    @Test
    fun `drops default split-default and reserved peer proxyCidrs under default config`() {
        val config =
            RuntimeJson.json.decodeFromString(
                NetworkConfig.serializer(),
                """{"network_name":"shared-mesh"}""",
            )
        val blocked =
            listOf(
                "0.0.0.0/0",
                "0.0.0.0/1",
                "128.0.0.0/1",
                "0.0.0.0/8",
                "127.0.0.0/8",
                "169.254.0.0/16",
                "224.0.0.0/4",
                "240.0.0.0/4",
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.144.144.5", 24),
                            proxyCidrs =
                                blocked +
                                    listOf(
                                        "192.168.1.0/24->0.0.0.0/0",
                                        "192.168.50.0/24",
                                    ),
                        ),
                    ),
            )

        val spec = TunRoutePlanner.plan("shared-mesh", config, info)!!
        val clashCidrs = ClashRouteGenerator.collectCidrs(listOf(info), listOf(config))

        val specRoutes = spec.routes.formatted()
        for (cidr in blocked) {
            assertFalse("VPN routes must not include $cidr", cidr in specRoutes)
            assertFalse("Clash CIDRs must not include $cidr", cidr in clashCidrs)
        }
        assertEquals(listOf("10.144.144.0/24", "192.168.50.0/24"), specRoutes)
        assertEquals(listOf("10.144.144.0/24", "192.168.50.0/24"), clashCidrs)
    }

    @Test
    fun `allows default and split-default routes only from peers matching exitNodes`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                exitNodes = listOf("10.144.144.5", "10.144.144.6"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.144.144.5", 24),
                            proxyCidrs = listOf("0.0.0.0/0", "127.0.0.0/8", "224.0.0.0/4", "0.0.0.0/8"),
                        ),
                        Route(
                            peerId = 3,
                            ipv4Addr = inet("10.144.144.6", 24),
                            hostname = "EXIT-GW",
                            proxyCidrs = listOf("0.0.0.0/1", "128.0.0.0/1", "169.254.0.0/16", "240.0.0.0/4"),
                        ),
                        Route(
                            peerId = 4,
                            ipv4Addr = inet("10.144.144.7", 24),
                            hostname = "untrusted-peer",
                            proxyCidrs = listOf("0.0.0.0/0", "192.168.60.0/24"),
                        ),
                    ),
            )

        val spec = TunRoutePlanner.plan("mesh", config, info)!!
        assertEquals(
            listOf("0.0.0.0/0", "0.0.0.0/1", "10.144.144.0/24", "128.0.0.0/1", "192.168.60.0/24"),
            spec.routes.formatted(),
        )
    }

    @Test
    fun `rejects peer spoofing configured exit node IP via hostname`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                exitNodes = listOf("10.144.144.1"),
            )
        val spoofRoute =
            Route(
                peerId = 2,
                ipv4Addr = inet("10.144.144.99", 24),
                hostname = "10.144.144.1",
                proxyCidrs = listOf("0.0.0.0/0", "0.0.0.0/1", "128.0.0.0/1"),
            )
        val noIpSpoofRoute =
            Route(
                peerId = 3,
                ipv4Addr = null,
                hostname = "10.144.144.1",
                proxyCidrs = listOf("0.0.0.0/0"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes = listOf(spoofRoute, noIpSpoofRoute),
            )

        assertFalse(TunRoutePlanner.matchesExitNode(spoofRoute, setOf("10.144.144.1")))
        assertFalse(TunRoutePlanner.matchesExitNode(noIpSpoofRoute, setOf("10.144.144.1")))

        val spec = TunRoutePlanner.plan("mesh", config, info)!!
        val specRoutes = spec.routes.formatted()
        assertFalse("0.0.0.0/0" in specRoutes)
        assertFalse("0.0.0.0/1" in specRoutes)
        assertFalse("128.0.0.0/1" in specRoutes)
        assertEquals(listOf("10.144.144.0/24"), specRoutes)
    }

    @Test
    fun `manual routes mode still honors explicit user routes including default route`() {
        val config =
            NetworkConfig(
                networkName = "manual",
                enableManualRoutes = true,
                routes = listOf("0.0.0.0/0", "192.168.50.0/24"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes = listOf(Route(peerId = 2, proxyCidrs = listOf("127.0.0.0/8"))),
            )

        val spec = TunRoutePlanner.plan("manual", config, info)!!
        assertEquals(listOf("0.0.0.0/0", "10.144.144.0/24", "192.168.50.0/24"), spec.routes.formatted())
    }

    @Test
    fun `isReservedNonRoutableCidr flags reserved ranges while allowing normal and default routes`() {
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("0.0.0.0/8"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("127.0.0.0/8"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("127.0.0.1/32"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("169.254.0.0/16"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("169.254.169.254/32"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("224.0.0.0/4"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("239.255.255.250/32"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("240.0.0.0/4"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("255.255.255.255/32"))
        assertTrue(TunRoutePlanner.isReservedNonRoutableCidr("not-a-cidr"))

        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("0.0.0.0/0"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("0.0.0.0/1"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("128.0.0.0/1"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("10.0.0.0/8"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("172.16.0.0/12"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("192.168.0.0/16"))
        assertFalse(TunRoutePlanner.isReservedNonRoutableCidr("100.64.0.0/10"))
    }

    @Test
    fun `TunPlanInputSnapshot matches reordered identical routes without re-planning and rejects diffs`() {
        val cfg = NetworkConfig(networkName = "mesh")
        val myIp = inet("10.144.144.2", 24)
        val r1 = Route(peerId = 1, ipv4Addr = inet("10.144.144.3", 24), proxyCidrs = listOf("10.1.0.0/16"), pathLatency = 10)
        val r2 = Route(peerId = 2, ipv4Addr = inet("10.144.144.4", 24), proxyCidrs = listOf("192.168.10.0/24"), pathLatency = 20)
        val r3 = Route(peerId = 3, ipv4Addr = inet("10.144.144.5", 24), proxyCidrs = emptyList(), pathLatency = 30)

        val baseInfo =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = myIp),
                routes = listOf(r1, r2, r3),
            )
        val planned = TunRoutePlanner.plan("mesh", cfg, baseInfo)
        val snapshot =
            VpnController.TunPlanInputSnapshot(
                config = cfg,
                virtualIpv4 = myIp,
                routes = baseInfo.routes,
                planned = planned,
            )

        val reordered =
            baseInfo.copy(
                routes =
                    listOf(
                        r1.copy(pathLatency = 99),
                        r3.copy(pathLatency = 1),
                        r2.copy(pathLatency = 5),
                    ),
            )
        assertTrue(snapshot.matches(cfg, reordered))

        val duplicateMismatch = baseInfo.copy(routes = listOf(r1, r1, r2))
        assertFalse(snapshot.matches(cfg, duplicateMismatch))

        val changedProxy =
            baseInfo.copy(
                routes = listOf(r1, r3, r2.copy(proxyCidrs = listOf("192.168.11.0/24"))),
            )
        assertFalse(snapshot.matches(cfg, changedProxy))

        val changedHostname =
            baseInfo.copy(
                routes = listOf(r1, r3.copy(hostname = "peer-3"), r2),
            )
        assertFalse(snapshot.matches(cfg, changedHostname))

        val changedSplitTunnel =
            VpnController.SplitTunnelOptions(
                mode = SplitTunnelMode.Exclude,
                apps = setOf("com.example.bank"),
            )
        assertFalse(snapshot.matches(cfg, baseInfo, changedSplitTunnel))
    }

    @Test
    fun `TunSpec equality reflects split tunnel mode and normalized sorted package list`() {
        val cfg = NetworkConfig(networkName = "mesh")
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
            )
        val selfPkg = "com.easytier.android.native"

        val offA =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Off,
                splitTunnelApps = listOf("com.bank.app"),
                selfPackageName = selfPkg,
            )!!
        val offB =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Off,
                splitTunnelApps = emptyList(),
                selfPackageName = selfPkg,
            )!!
        assertEquals(SplitTunnelMode.Off, offA.splitTunnelMode)
        assertEquals(emptyList<String>(), offA.splitTunnelApps)
        assertEquals(offA, offB)

        val excludeUnordered =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelApps = listOf(" com.z.app ", "com.a.app", "com.z.app", selfPkg, ""),
                selfPackageName = selfPkg,
            )!!
        val excludeOrdered =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelApps = listOf("com.a.app", "com.z.app"),
                selfPackageName = selfPkg,
            )!!
        assertEquals(SplitTunnelMode.Exclude, excludeUnordered.splitTunnelMode)
        assertEquals(listOf("com.a.app", "com.z.app"), excludeUnordered.splitTunnelApps)
        assertEquals(excludeOrdered, excludeUnordered)
        assertNotEquals(offA, excludeOrdered)

        val includeSameApps =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Include,
                splitTunnelApps = listOf("com.a.app", "com.z.app"),
                selfPackageName = selfPkg,
            )!!
        assertEquals(SplitTunnelMode.Include, includeSameApps.splitTunnelMode)
        assertNotEquals(excludeOrdered, includeSameApps)

        // Empty include list (or containing only self package) falls back to Off
        val emptyInclude =
            TunRoutePlanner.plan(
                instanceName = "mesh",
                config = cfg,
                info = info,
                splitTunnelMode = SplitTunnelMode.Include,
                splitTunnelApps = listOf(selfPkg, "  "),
                selfPackageName = selfPkg,
            )!!
        assertEquals(SplitTunnelMode.Off, emptyInclude.splitTunnelMode)
        assertEquals(emptyList<String>(), emptyInclude.splitTunnelApps)
        assertEquals(offA, emptyInclude)
    }

    @Test
    fun `isExitCapableRoute detects default and split-default proxy routes including NAT mappings`() {
        assertTrue(TunRoutePlanner.isExitCapableRoute(Route(peerId = 1, proxyCidrs = listOf("0.0.0.0/0"))))
        assertTrue(TunRoutePlanner.isExitCapableRoute(Route(peerId = 2, proxyCidrs = listOf("0.0.0.0/1"))))
        assertTrue(TunRoutePlanner.isExitCapableRoute(Route(peerId = 3, proxyCidrs = listOf("128.0.0.0/1"))))
        assertTrue(
            TunRoutePlanner.isExitCapableRoute(
                Route(peerId = 4, proxyCidrs = listOf("192.168.1.0/24->0.0.0.0/0")),
            ),
        )
        assertTrue(
            TunRoutePlanner.isExitCapableRoute(
                Route(peerId = 5, proxyCidrs = listOf("10.0.0.5/0")),
            ),
        )
        assertFalse(
            TunRoutePlanner.isExitCapableRoute(
                Route(peerId = 6, proxyCidrs = listOf("192.168.1.0/24", "10.0.0.0/8", "invalid")),
            ),
        )
        assertFalse(TunRoutePlanner.isExitCapableRoute(Route(peerId = 7, proxyCidrs = emptyList())))
    }

    @Test
    fun `isValidExitNodeIpv4 accepts valid non-zero IPv4 and rejects invalid or zero values`() {
        assertTrue(TunRoutePlanner.isValidExitNodeIpv4("10.144.144.5"))
        assertTrue(TunRoutePlanner.isValidExitNodeIpv4(" 192.168.1.1 "))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4("0.0.0.0"))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4(""))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4("10.144.144.5/24"))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4("exit-gw"))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4("2001:db8::1"))
        assertFalse(TunRoutePlanner.isValidExitNodeIpv4("256.1.1.1"))
    }

    private fun cidrContains(
        cidr: String,
        ip: String,
    ): Boolean {
        val slash = cidr.indexOf('/')
        val net = ClashRouteGenerator.parseIpv4(cidr.take(slash))!!
        val prefix = cidr.substring(slash + 1).toInt()
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val target = ClashRouteGenerator.parseIpv4(ip)!!
        return (target and mask) == (net and mask)
    }

    private fun cidrRange(cidr: String): Pair<Long, Long> {
        val slash = cidr.indexOf('/')
        val net = ClashRouteGenerator.parseIpv4(cidr.take(slash))!!
        val prefix = cidr.substring(slash + 1).toInt()
        val hostMask = if (prefix == 32) 0L else (1L shl (32 - prefix)) - 1L
        return net to (net or hostMask)
    }

    @Test
    fun `allowLanAccess subtracts private LAN and local ranges from default route while retaining mesh and proxyCidrs`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                exitNodes = listOf("10.126.126.2"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.126.126.1", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.126.126.2", 24),
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                        Route(
                            peerId = 3,
                            ipv4Addr = inet("10.199.0.5", 24),
                            proxyCidrs = listOf("192.168.50.0/24"),
                        ),
                    ),
            )

        val fullTunnel = TunRoutePlanner.plan("mesh", config, info, allowLanAccess = false)!!
        assertTrue(parsed("0.0.0.0/0") in fullTunnel.routes)

        val lanBypass = TunRoutePlanner.plan("mesh", config, info, allowLanAccess = true)!!
        val lanBypassRoutes = lanBypass.routes.formatted()
        assertFalse("0.0.0.0/0" in lanBypassRoutes)
        assertFalse("0.0.0.0/1" in lanBypassRoutes)
        assertFalse("128.0.0.0/1" in lanBypassRoutes)

        // Local virtual subnet, peer virtual subnet, and explicit remote proxyCidrs are retained
        assertTrue("10.126.126.0/24" in lanBypassRoutes)
        assertTrue("10.199.0.0/24" in lanBypassRoutes)
        assertTrue("192.168.50.0/24" in lanBypassRoutes)

        // Every planned route passes EasyTierVpnService's reserved/non-routable check
        for (route in lanBypass.routes) {
            assertFalse("Route $route must not be rejected as reserved", TunRoutePlanner.isReservedNonRoutableCidr(route))
        }

        val subtractedOnly = TunRoutePlanner.subtractLanRanges("0.0.0.0/0")
        // Verify subtracted CIDRs are non-overlapping
        val ranges = subtractedOnly.map(::cidrRange).sortedBy { it.first }
        for (i in 1 until ranges.size) {
            assertTrue(
                "Subtracted CIDRs must not overlap: ${ranges[i - 1]} vs ${ranges[i]}",
                ranges[i - 1].second < ranges[i].first,
            )
        }

        // Local LAN, link-local, multicast, broadcast, loopback IPs must NOT match subtracted routes
        val excludedIps =
            listOf(
                "0.0.0.1",
                "10.0.0.1",
                "10.126.126.2",
                "10.255.255.254",
                "127.0.0.1",
                "169.254.1.1",
                "172.16.0.1",
                "172.31.255.254",
                "192.168.0.1",
                "192.168.1.100",
                "192.168.255.254",
                "224.0.0.251",
                "239.255.255.250",
                "255.255.255.255",
            )
        for (ip in excludedIps) {
            assertFalse(
                "Excluded IP $ip must not be matched by subtracted default routes",
                subtractedOnly.any { cidrContains(it, ip) },
            )
        }

        // Local Wi-Fi (192.168.1.1) must not match any planned route, while mesh & remote proxy do
        assertFalse(lanBypassRoutes.any { cidrContains(it, "192.168.1.1") })
        assertTrue(lanBypassRoutes.any { cidrContains(it, "10.126.126.2") })
        assertTrue(lanBypassRoutes.any { cidrContains(it, "192.168.50.10") })

        // Public internet IPs adjacent to every excluded boundary must still match
        val publicIps =
            listOf(
                "1.1.1.1",
                "8.8.8.8",
                "9.255.255.255",
                "11.0.0.1",
                "100.64.0.1",
                "126.255.255.254",
                "128.0.0.1",
                "169.253.255.254",
                "169.255.0.1",
                "172.15.255.254",
                "172.32.0.1",
                "192.167.255.254",
                "192.169.0.1",
                "223.255.255.254",
            )
        for (ip in publicIps) {
            assertTrue(
                "Public IP $ip must be matched by LAN-bypass exit routes",
                lanBypassRoutes.any { cidrContains(it, ip) },
            )
        }
    }

    @Test
    fun `allowLanAccess produces identical route set for 0-0-0-0-0 and split-default 0-0-0-0-1 plus 128-0-0-0-1`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                exitNodes = listOf("10.126.126.2"),
            )
        val infoFullDefault =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.126.126.1", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.126.126.2", 24),
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
            )
        val infoSplitDefault =
            infoFullDefault.copy(
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.126.126.2", 24),
                            proxyCidrs = listOf("0.0.0.0/1", "128.0.0.0/1"),
                        ),
                    ),
            )

        val specFull = TunRoutePlanner.plan("mesh", config, infoFullDefault, allowLanAccess = true)!!
        val specSplit = TunRoutePlanner.plan("mesh", config, infoSplitDefault, allowLanAccess = true)!!
        assertEquals(specFull.routes, specSplit.routes)
    }

    @Test
    fun `allowLanAccess does not alter explicit manual routes`() {
        val cfg =
            NetworkConfig(
                networkName = "manual",
                enableManualRoutes = true,
                routes = listOf("0.0.0.0/0", "192.168.10.0/24"),
                exitNodes = listOf("10.126.126.2"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.126.126.1", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.126.126.2", 24),
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
            )
        val specOff = TunRoutePlanner.plan("manual", cfg, info, allowLanAccess = false)!!
        val specOn = TunRoutePlanner.plan("manual", cfg, info, allowLanAccess = true)!!
        assertEquals(listOf("0.0.0.0/0", "10.126.126.0/24", "192.168.10.0/24"), specOff.routes.formatted())
        assertEquals(specOff, specOn)
    }

    @Test
    fun `acceptPeerSubnets false omits remote subnets but keeps peer IPv4 and exit routes`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                exitNodes = listOf("10.144.144.5"),
                acceptPeerSubnets = false,
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.144.144.5", 24),
                            hostname = "exit-gw",
                            proxyCidrs =
                                listOf(
                                    "0.0.0.0/0",
                                    "0.0.0.0/1",
                                    "128.0.0.0/1",
                                    "192.168.1.0/24",
                                ),
                        ),
                        Route(
                            peerId = 3,
                            ipv4Addr = inet("10.199.0.8", 24),
                            hostname = "office-gw",
                            proxyCidrs = listOf("10.50.0.0/16", "192.168.2.0/24->10.60.0.0/16"),
                        ),
                    ),
            )

        val spec = TunRoutePlanner.plan("mesh", config, info)!!
        assertEquals(
            listOf("0.0.0.0/0", "0.0.0.0/1", "10.144.144.0/24", "10.199.0.0/24", "128.0.0.0/1"),
            spec.routes.formatted(),
        )
    }

    @Test
    fun `excludedPeerSubnets omits only matching normalized and NAT-mapped CIDRs`() {
        val config =
            NetworkConfig(
                networkName = "mesh",
                acceptPeerSubnets = true,
                excludedPeerSubnets =
                    listOf(
                        "192.168.1.55/24",
                        "192.168.99.0/24->10.20.30.9/24",
                    ),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo = MyNodeInfo(virtualIpv4 = inet("10.144.144.2", 24)),
                routes =
                    listOf(
                        Route(
                            peerId = 2,
                            ipv4Addr = inet("10.144.144.5", 24),
                            hostname = "home-router",
                            proxyCidrs =
                                listOf(
                                    "192.168.1.0/24",
                                    "172.16.0.0/24->10.20.30.0/24",
                                    "10.50.0.0/16",
                                ),
                        ),
                        Route(
                            peerId = 3,
                            ipv4Addr = inet("10.144.144.6", 24),
                            hostname = "nas-box",
                            proxyCidrs = listOf("172.16.20.0/24"),
                        ),
                    ),
            )

        val spec = TunRoutePlanner.plan("mesh", config, info)!!
        assertEquals(
            listOf("10.50.0.0/16", "10.144.144.0/24", "172.16.20.0/24"),
            spec.routes.formatted(),
        )
    }

    @Test
    fun `legacy saved network config JSON deserializes with acceptPeerSubnets true and empty excludedPeerSubnets`() {
        val decoded =
            RuntimeJson.json.decodeFromString(
                NetworkConfig.serializer(),
                """{"network_name":"legacy-mesh"}""",
            )
        assertTrue(decoded.acceptPeerSubnets)
        assertEquals(emptyList<String>(), decoded.excludedPeerSubnets)
    }

    @Test
    fun `ParsedCidr pack and unpack round-trips boundary values and rejects corrupt entries`() {
        val samples =
            listOf(
                ParsedCidr.of(0x00000000L, 0),
                ParsedCidr.of(0x00000000L, 1),
                ParsedCidr.of(0x80000000L, 1),
                ParsedCidr.of(0x0A909000L, 24),
                ParsedCidr.of(0xC0A80100L, 24),
                ParsedCidr.of(0xFFFFFFFFL, 32),
            )
        val packed = EasyTierVpnService.packRoutes(samples)
        assertEquals(samples, EasyTierVpnService.unpackRoutes(packed))
        assertEquals("10.144.144.0", ParsedCidr.of(0x0A909005L, 24).formatNetworkAddress())

        // Corrupt prefix length > 32 or non-zero upper bits rejected safely
        assertNull(ParsedCidr.unpack(33L))
        assertNull(ParsedCidr.unpack(0xFFL))
        assertNull(ParsedCidr.unpack(1L shl 40))
        assertEquals(emptyList<ParsedCidr>(), EasyTierVpnService.unpackRoutes(longArrayOf()))
        assertEquals(
            listOf(ParsedCidr.of(0x0A909000L, 24)),
            EasyTierVpnService.unpackRoutes(longArrayOf(33L, ParsedCidr.of(0x0A909000L, 24).pack(), 1L shl 42)),
        )
    }

    @Test
    fun `ExitNodeIndex matches plain IPv4 and CIDR entries in O(1) while rejecting malformed or spoofed entries`() {
        val index =
            TunRoutePlanner.ExitNodeIndex.from(
                listOf(
                    " 10.144.144.5 ",
                    "10.144.144.6/24",
                    "",
                    "   ",
                    "not-an-ip",
                    "010.144.144.7",
                    "10.144.144.8/33",
                ),
            )
        assertTrue(TunRoutePlanner.matchesExitNode(Route(peerId = 1, ipv4Addr = inet("10.144.144.5", 24)), index))
        assertTrue(TunRoutePlanner.matchesExitNode(Route(peerId = 2, ipv4Addr = inet("10.144.144.5", 16)), index))
        assertTrue(TunRoutePlanner.matchesExitNode(Route(peerId = 3, ipv4Addr = inet("10.144.144.6", 24)), index))
        assertFalse(TunRoutePlanner.matchesExitNode(Route(peerId = 4, ipv4Addr = inet("10.144.144.6", 16)), index))
        assertFalse(TunRoutePlanner.matchesExitNode(Route(peerId = 5, ipv4Addr = inet("10.144.144.7", 24)), index))
        assertFalse(TunRoutePlanner.matchesExitNode(Route(peerId = 6, ipv4Addr = null, hostname = "10.144.144.5"), index))
        assertFalse(
            TunRoutePlanner.matchesExitNode(Route(peerId = 7, ipv4Addr = inet("10.144.144.5", 24)), TunRoutePlanner.ExitNodeIndex.EMPTY),
        )
    }
}
