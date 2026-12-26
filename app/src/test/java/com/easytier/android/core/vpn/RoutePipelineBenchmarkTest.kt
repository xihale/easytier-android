package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.clash.ParsedCidr
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.screens.status.projectStatusUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JVM 基准与回归测试：
 * 1. 验证二进制 [ParsedCidr] 管线与 O(1) 出口节点索引在 500 节点 / 50 出口节点规模下
 *    与旧字符串/线性扫描基线的路由集合完全一致；
 * 2. 验证 Intent 打包/解包与旧版字符串 `EXTRA_PROXY_CIDRS` 兼容性；
 * 3. 在 500 节点 / 50 出口节点上对比规划与状态投影耗时。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RoutePipelineBenchmarkTest {
    private data class LargeTopologyFixture(
        val config: NetworkConfig,
        val info: NetworkInstanceRunningInfo,
        val savedNetwork: SavedNetwork,
    )

    private fun buildFixture(
        peerCount: Int = 500,
        exitNodeCount: Int = 50,
    ): LargeTopologyFixture {
        val routes = ArrayList<Route>(peerCount)
        val exitNodes = ArrayList<String>(exitNodeCount)
        for (i in 0 until peerCount) {
            val thirdOctet = 10 + (i / 200)
            val fourthOctet = 1 + (i % 200)
            val ipLong = (10L shl 24) or (144L shl 16) or (thirdOctet.toLong() shl 8) or fourthOctet.toLong()
            val peerInet = Ipv4Inet(address = Ipv4Addr(ipLong), networkLength = 24)
            val proxyCidrs = ArrayList<String>(4)
            proxyCidrs.add("192.168.${i % 250}.${(i % 200) + 1}/24")
            proxyCidrs.add("172.20.${i % 200}.0/24->10.${50 + (i % 150)}.${i % 200}.5/24")
            if (i % 10 == 0) {
                proxyCidrs.add("0.0.0.0/0")
            }
            if (i % 17 == 0) {
                proxyCidrs.add("127.0.0.0/8")
                proxyCidrs.add("224.0.0.0/4")
                proxyCidrs.add("not-a-cidr")
            }
            routes.add(
                Route(
                    peerId = i + 2L,
                    ipv4Addr = peerInet,
                    hostname = "peer-$i",
                    cost = 1L,
                    nextHopPeerId = i + 2L,
                    pathLatency = 15L + (i % 40),
                    proxyCidrs = proxyCidrs,
                ),
            )
            if (i < exitNodeCount) {
                if (i % 2 == 0) {
                    exitNodes.add(peerInet.toIpString()!!)
                } else {
                    exitNodes.add(peerInet.toCidrString()!!)
                }
            }
        }
        val config =
            NetworkConfig(
                networkName = "bench-mesh",
                exitNodes = exitNodes,
                acceptPeerSubnets = true,
                excludedPeerSubnets = listOf("192.168.0.0/24", "192.168.1.99/24"),
            )
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900101L), networkLength = 24),
                        hostname = "self",
                        peerId = 1L,
                    ),
                routes = routes,
                running = true,
            )
        return LargeTopologyFixture(
            config = config,
            info = info,
            savedNetwork = SavedNetwork(id = "bench-1", config = config),
        )
    }

    /** 模拟旧版字符串归一化 + O(E) 线性扫描的基线路由规划逻辑，用于精确集合对账与性能对比。 */
    private fun baselinePlanRoutes(
        config: NetworkConfig,
        info: NetworkInstanceRunningInfo,
        allowLanAccess: Boolean = false,
    ): Set<String> {
        val ipv4Cidr = info.myNodeInfo?.virtualIpv4?.toCidrString() ?: return emptySet()
        val rawRoutes = ArrayList<String>(8 + info.routes.size * 2)
        rawRoutes.add(ipv4Cidr)
        val exitNodes =
            config.exitNodes
                .orEmpty()
                .map { it.trim() }
                .filterTo(HashSet()) { it.isNotEmpty() }
        val excludedSubnets =
            if (config.acceptPeerSubnets && config.excludedPeerSubnets.isNotEmpty()) {
                config.excludedPeerSubnets.mapNotNullTo(HashSet()) { TunRoutePlanner.normalizeTargetCidr(it) }
            } else {
                emptySet()
            }
        for (route in info.routes) {
            route.ipv4Addr?.toCidrString()?.let { peerCidr ->
                val normalizedPeer = ClashRouteGenerator.parseNormalizedCidr(peerCidr)?.format()
                if (normalizedPeer != null && TunRoutePlanner.isSafePeerProxyCidr(normalizedPeer, allowDefaultRoute = false)) {
                    rawRoutes.add(normalizedPeer)
                }
            }
            val peerIp = route.ipv4Addr?.toIpString()
            val peerCidr = route.ipv4Addr?.toCidrString()
            val allowDefaultRoute =
                (peerIp != null && exitNodes.any { it.equals(peerIp, ignoreCase = true) }) ||
                    (peerCidr != null && exitNodes.any { it.equals(peerCidr, ignoreCase = true) })
            for (proxy in route.proxyCidrs) {
                val normalized = TunRoutePlanner.normalizeTargetCidr(proxy) ?: continue
                val isDefault = TunRoutePlanner.isDefaultRouteCidr(normalized)
                if (!isDefault) {
                    if (!config.acceptPeerSubnets) continue
                    if (normalized in excludedSubnets) continue
                }
                if (TunRoutePlanner.isSafePeerProxyCidr(normalized, allowDefaultRoute = allowDefaultRoute)) {
                    if (allowLanAccess && isDefault) {
                        rawRoutes.addAll(TunRoutePlanner.subtractLanRanges(normalized))
                    } else {
                        rawRoutes.add(normalized)
                    }
                }
            }
        }
        return rawRoutes.mapNotNull { ClashRouteGenerator.parseNormalizedCidr(it)?.format() }.toHashSet()
    }

    /** 模拟旧版 2 秒状态投影中的 O(E) 线性出口节点扫描与重复字符串解析，用于性能对比。 */
    private fun baselineStatusExitAndSubnetScan(
        config: NetworkConfig,
        info: NetworkInstanceRunningInfo,
    ): Pair<Int, Int> {
        val exitNodeSet =
            config.exitNodes
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        var selectedCount = 0
        val subnets = HashSet<String>()
        for (route in info.routes) {
            val peerIp = route.ipv4Addr?.toIpString()
            if (peerIp != null && TunRoutePlanner.isValidExitNodeIpv4(peerIp)) {
                val peerCidr = route.ipv4Addr?.toCidrString()
                val matched =
                    exitNodeSet.any { it.equals(peerIp, ignoreCase = true) } ||
                        (peerCidr != null && exitNodeSet.any { it.equals(peerCidr, ignoreCase = true) })
                if (matched) selectedCount++
                route.proxyCidrs.any { proxy ->
                    val normalized = TunRoutePlanner.normalizeTargetCidr(proxy) ?: return@any false
                    TunRoutePlanner.isDefaultRouteCidr(normalized)
                }
            }
            for (proxy in route.proxyCidrs) {
                val normalized = TunRoutePlanner.normalizeTargetCidr(proxy) ?: continue
                if (!TunRoutePlanner.isSafeRemoteSubnetCidr(normalized)) continue
                subnets.add(normalized)
            }
        }
        return selectedCount to subnets.size
    }

    @Test
    fun `binary pipeline matches baseline route set parity on 500 peer routes and 50 exit nodes`() {
        val fixture = buildFixture(peerCount = 500, exitNodeCount = 50)

        // 1. Full tunnel parity
        val expectedFull = baselinePlanRoutes(fixture.config, fixture.info, allowLanAccess = false)
        val actualFullSpec = TunRoutePlanner.plan("bench-mesh", fixture.config, fixture.info, allowLanAccess = false)!!
        val actualFull = actualFullSpec.routes.mapTo(HashSet()) { it.format() }
        assertEquals(expectedFull, actualFull)

        // 2. LAN bypass parity
        val expectedLan = baselinePlanRoutes(fixture.config, fixture.info, allowLanAccess = true)
        val actualLanSpec = TunRoutePlanner.plan("bench-mesh", fixture.config, fixture.info, allowLanAccess = true)!!
        val actualLan = actualLanSpec.routes.mapTo(HashSet()) { it.format() }
        assertEquals(expectedLan, actualLan)

        // 3. Status projection parity
        val (expectedSelected, expectedSubnetCount) = baselineStatusExitAndSubnetScan(fixture.config, fixture.info)
        val uiState =
            projectStatusUiState(
                states = mapOf("bench-mesh" to InstanceState.Running(fixture.info)),
                savedNetworks = listOf(fixture.savedNetwork),
            )
        val exitGroup = uiState.exitNodes.single()
        assertEquals(expectedSelected, exitGroup.candidates.count { it.isSelected })
        assertEquals(expectedSubnetCount, uiState.subnetRoutes.single().totalCount)
    }

    @Test
    fun `EasyTierVpnService Intent route extraction supports packed arrays, legacy strings, and empty or missing extras`() {
        val expected =
            listOf(
                ParsedCidr.of(0x00000000L, 0),
                ParsedCidr.of(0x0A909000L, 24),
                ParsedCidr.of(0xC0A83200L, 24),
            )

        // 1. Packed primitive LongArray extra
        val packedIntent =
            Intent().putExtra(
                EasyTierVpnService.EXTRA_PACKED_ROUTES,
                EasyTierVpnService.packRoutes(expected),
            )
        assertEquals(expected, EasyTierVpnService.extractRoutesFromIntent(packedIntent))

        // 2. Empty packed array does not fall back to legacy strings
        val emptyPackedIntent =
            Intent()
                .putExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES, LongArray(0))
                .putStringArrayListExtra(EasyTierVpnService.EXTRA_PROXY_CIDRS, arrayListOf("10.0.0.0/8"))
        assertEquals(emptyList<ParsedCidr>(), EasyTierVpnService.extractRoutesFromIntent(emptyPackedIntent))

        // 3. Legacy string ArrayList extra parses valid entries and reports invalid entries
        val invalidSeen = mutableListOf<String>()
        val legacyIntent =
            Intent().putStringArrayListExtra(
                EasyTierVpnService.EXTRA_PROXY_CIDRS,
                arrayListOf("0.0.0.0/0", "10.144.144.9/24", "bad-cidr", "192.168.50.7/24"),
            )
        assertEquals(
            expected,
            EasyTierVpnService.extractRoutesFromIntent(legacyIntent) { invalidSeen.add(it) },
        )
        assertEquals(listOf("bad-cidr"), invalidSeen)

        // 4. Null or missing extras return empty list safely
        assertEquals(emptyList<ParsedCidr>(), EasyTierVpnService.extractRoutesFromIntent(null))
        assertEquals(emptyList<ParsedCidr>(), EasyTierVpnService.extractRoutesFromIntent(Intent()))
    }

    @Test
    fun `benchmark binary ParsedCidr pipeline and ExitNodeIndex on 500 peer routes and 50 exit nodes`() {
        val fixture = buildFixture(peerCount = 500, exitNodeCount = 50)
        val states = mapOf("bench-mesh" to InstanceState.Running(fixture.info))
        val savedNetworks = listOf(fixture.savedNetwork)

        // Warmup JIT
        repeat(20) {
            baselinePlanRoutes(fixture.config, fixture.info)
            TunRoutePlanner.plan("bench-mesh", fixture.config, fixture.info)
            ClashRouteGenerator.collectCidrs(listOf(fixture.info), listOf(fixture.config))
            baselineStatusExitAndSubnetScan(fixture.config, fixture.info)
            projectStatusUiState(states, savedNetworks)
        }

        val iterations = 100

        var baselinePlanCount = 0
        val baselinePlanStart = System.nanoTime()
        repeat(iterations) {
            baselinePlanCount = baselinePlanRoutes(fixture.config, fixture.info).size
        }
        val baselinePlanMs = (System.nanoTime() - baselinePlanStart) / 1_000_000.0

        var optimizedPlanCount = 0
        val optimizedPlanStart = System.nanoTime()
        repeat(iterations) {
            optimizedPlanCount = TunRoutePlanner.plan("bench-mesh", fixture.config, fixture.info)!!.routes.size
        }
        val optimizedPlanMs = (System.nanoTime() - optimizedPlanStart) / 1_000_000.0

        var clashCount = 0
        val clashStart = System.nanoTime()
        repeat(iterations) {
            clashCount = ClashRouteGenerator.collectCidrs(listOf(fixture.info), listOf(fixture.config)).size
        }
        val clashMs = (System.nanoTime() - clashStart) / 1_000_000.0

        var statusSubnetCount = 0
        val statusStart = System.nanoTime()
        repeat(iterations) {
            statusSubnetCount = projectStatusUiState(states, savedNetworks).subnetRoutes.single().totalCount
        }
        val statusMs = (System.nanoTime() - statusStart) / 1_000_000.0

        assertEquals(baselinePlanCount, optimizedPlanCount)
        assertTrue(clashCount > 0)
        assertTrue(statusSubnetCount > 0)
        assertTrue(
            "Expected binary TunRoutePlanner.plan (${optimizedPlanMs}ms) to be faster than baseline (${baselinePlanMs}ms)",
            optimizedPlanMs < baselinePlanMs,
        )

        println(
            "BENCHMARK_RESULT: plan_500x$iterations baseline=${"%.2f".format(baselinePlanMs)}ms " +
                "binary=${"%.2f".format(optimizedPlanMs)}ms " +
                "speedup=${"%.2f".format(baselinePlanMs / optimizedPlanMs)}x, " +
                "clash_collect_500x$iterations=${"%.2f".format(clashMs)}ms, " +
                "status_project_500x$iterations=${"%.2f".format(statusMs)}ms",
        )
    }
}
