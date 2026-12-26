package com.easytier.android.core.vpn

import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.clash.ParsedCidr
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.store.SplitTunnelMode

/**
 * 系统 VPN（TUN）接口目标规格。
 *
 * 作为不可变值对象用于幂等对账：仅当 [TunSpec] 任一字段真正发生变化
 * （例如 DHCP 虚拟 IP 变更、远端节点通告新的子网代理路由、MTU 或 DNS 变更）时，
 * [VpnController] 才通知 [EasyTierVpnService] 热切换重建 TUN，消除后台冗余轮询。
 */
internal data class TunSpec(
    val instanceName: String,
    val ipv4Cidr: String,
    val routes: List<ParsedCidr>,
    val magicDns: Boolean,
    val dnsZone: String?,
    val mtu: Int,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Off,
    val splitTunnelApps: List<String> = emptyList(),
    val displayName: String = instanceName,
)

/**
 * 纯 JVM 的 TUN 路由与接口参数规划器（无 Android 依赖，可单测）。
 */
internal object TunRoutePlanner {
    const val DEFAULT_MTU = 1380
    const val MIN_MTU = 1280
    const val MAX_MTU = 1500

    /**
     * 规范化后的出口节点 O(1) 哈希索引：按单网络构建一次，避免每节点 O(E) 线性扫描与字符串分配。
     * 同时支持纯 IPv4（如 `"10.144.144.5"`）与带主机位的 CIDR（如 `"10.144.144.5/24"`）条目。
     */
    internal class ExitNodeIndex private constructor(
        private val ipAddrs: Set<Long>,
        private val hostCidrs: Set<Long>,
    ) {
        fun isEmpty(): Boolean = ipAddrs.isEmpty() && hostCidrs.isEmpty()

        fun containsIp(addr: Long): Boolean = ipAddrs.isNotEmpty() && addr in ipAddrs

        fun containsHostCidr(
            addr: Long,
            networkLength: Long,
        ): Boolean {
            if (hostCidrs.isEmpty() || networkLength !in 0L..32L) return false
            return packHostCidr(addr, networkLength.toInt()) in hostCidrs
        }

        companion object {
            val EMPTY = ExitNodeIndex(emptySet(), emptySet())

            private fun packHostCidr(
                addr: Long,
                networkLength: Int,
            ): Long = ((addr and 0xFFFFFFFFL) shl 8) or (networkLength.toLong() and 0xFFL)

            fun from(exitNodes: Collection<String>): ExitNodeIndex {
                if (exitNodes.isEmpty()) return EMPTY
                var ips: HashSet<Long>? = null
                var cidrs: HashSet<Long>? = null
                for (raw in exitNodes) {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) continue
                    val slash = trimmed.indexOf('/')
                    if (slash < 0) {
                        val addr = ClashRouteGenerator.parseIpv4(trimmed) ?: continue
                        if (ClashRouteGenerator.formatIpv4(addr) == trimmed) {
                            (ips ?: HashSet<Long>().also { ips = it }).add(addr)
                        }
                    } else if (slash > 0) {
                        val ipPart = trimmed.substring(0, slash)
                        val lenPart = trimmed.substring(slash + 1)
                        val addr = ClashRouteGenerator.parseIpv4(ipPart) ?: continue
                        val len = lenPart.toIntOrNull()?.takeIf { it in 0..32 } ?: continue
                        if (ClashRouteGenerator.formatIpv4(addr) == ipPart && len.toString() == lenPart) {
                            (cidrs ?: HashSet<Long>().also { cidrs = it }).add(packHostCidr(addr, len))
                        }
                    }
                }
                val resolvedIps = ips
                val resolvedCidrs = cidrs
                if (resolvedIps == null && resolvedCidrs == null) return EMPTY
                return ExitNodeIndex(
                    ipAddrs = resolvedIps ?: emptySet(),
                    hostCidrs = resolvedCidrs ?: emptySet(),
                )
            }
        }
    }

    fun plan(
        instanceName: String,
        config: NetworkConfig,
        info: NetworkInstanceRunningInfo,
        splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Off,
        splitTunnelApps: Collection<String> = emptyList(),
        selfPackageName: String? = null,
        allowLanAccess: Boolean = false,
        displayName: String = config.networkName,
    ): TunSpec? {
        if (config.noTun == true) return null
        val virtualIpv4 = info.myNodeInfo?.virtualIpv4 ?: return null
        val ipv4Cidr = virtualIpv4.toCidrString() ?: return null

        val routeSet = HashSet<ParsedCidr>(8 + info.routes.size * 2)
        // 显式加入本机虚拟网段路由：部分定制 ROM 仅靠 addAddress 不会自动下发完整子网路由
        ClashRouteGenerator.normalizeInet(virtualIpv4)?.let(routeSet::add)

        // 手动路由表开启时按显式路由表下发；否则自动收敛远端对等网段与子网代理
        if (config.enableManualRoutes == true && !config.routes.isNullOrEmpty()) {
            for (manualRoute in config.routes) {
                ClashRouteGenerator.parseNormalizedCidr(manualRoute)?.let(routeSet::add)
            }
        } else {
            val exitNodeIndex = ExitNodeIndex.from(config.exitNodes.orEmpty())
            val acceptPeerSubnets = config.acceptPeerSubnets
            val excludedSubnets =
                if (acceptPeerSubnets && config.excludedPeerSubnets.isNotEmpty()) {
                    config.excludedPeerSubnets.mapNotNullTo(HashSet()) { parseTargetCidr(it) }
                } else {
                    emptySet()
                }
            for (route in info.routes) {
                // 跨网段静态 IP 对等节点也能直走 TUN，不会漏向物理默认网关
                ClashRouteGenerator.normalizeInet(route.ipv4Addr)?.let { peerCidr ->
                    if (isSafePeerProxyCidr(peerCidr, allowDefaultRoute = false)) {
                        routeSet.add(peerCidr)
                    }
                }
                val allowDefaultRoute = matchesExitNode(route, exitNodeIndex)
                for (proxy in route.proxyCidrs) {
                    val parsed = parseTargetCidr(proxy) ?: continue
                    val isDefault = isDefaultRouteCidr(parsed)
                    if (!isDefault) {
                        if (!acceptPeerSubnets) continue
                        if (parsed in excludedSubnets) continue
                    }
                    if (isSafePeerProxyCidr(parsed, allowDefaultRoute = allowDefaultRoute)) {
                        if (allowLanAccess && isDefault) {
                            subtractLanRangesInto(parsed, routeSet)
                        } else {
                            routeSet.add(parsed)
                        }
                    }
                }
            }
        }

        val normalizedRoutes = routeSet.sorted()

        val magicDns = config.enableMagicDns
        val dnsZone = if (magicDns) TomlGenerator.effectiveDnsZone(config) else null
        val mtu = (config.mtu ?: DEFAULT_MTU).coerceIn(MIN_MTU, MAX_MTU)
        val (effectiveSplitMode, effectiveSplitApps) =
            normalizeSplitTunnel(
                mode = splitTunnelMode,
                apps = splitTunnelApps,
                selfPackageName = selfPackageName,
            )

        return TunSpec(
            instanceName = instanceName,
            ipv4Cidr = ipv4Cidr,
            routes = normalizedRoutes,
            magicDns = magicDns,
            dnsZone = dnsZone,
            mtu = mtu,
            splitTunnelMode = effectiveSplitMode,
            splitTunnelApps = effectiveSplitApps,
            displayName = displayName.ifBlank { instanceName },
        )
    }

    /**
     * 规范化分应用代理配置：
     * - 去除空白、去重、过滤自身包名并按字典序排序，保证 [TunSpec] 等值判断稳定；
     * - [SplitTunnelMode.Off] 不携带包名列表，避免关闭状态下修改列表触发无效 TUN 重建；
     * - [SplitTunnelMode.Include] 在有效包名列表为空时回退为 [SplitTunnelMode.Off]，
     *   防止空白名单静默导致所有应用均不走隧道。
     */
    internal fun normalizeSplitTunnel(
        mode: SplitTunnelMode,
        apps: Collection<String>,
        selfPackageName: String? = null,
    ): Pair<SplitTunnelMode, List<String>> {
        if (mode == SplitTunnelMode.Off) {
            return SplitTunnelMode.Off to emptyList()
        }
        val normalizedApps =
            apps
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != selfPackageName }
                .distinct()
                .sorted()
                .toList()
        if (mode == SplitTunnelMode.Include && normalizedApps.isEmpty()) {
            return SplitTunnelMode.Off to emptyList()
        }
        return mode to normalizedApps
    }

    private data class Ipv4Range(
        val start: Long,
        val end: Long,
    )

    private val RESERVED_NON_ROUTABLE_RANGES =
        listOf(
            Ipv4Range(0x00000000L, 0x00FFFFFFL), // 0.0.0.0/8 ("this" network)
            Ipv4Range(0x7F000000L, 0x7FFFFFFFL), // 127.0.0.0/8 (loopback)
            Ipv4Range(0xA9FE0000L, 0xA9FEFFFFL), // 169.254.0.0/16 (link-local)
            Ipv4Range(0xE0000000L, 0xEFFFFFFFL), // 224.0.0.0/4 (multicast)
            Ipv4Range(0xF0000000L, 0xFFFFFFFFL), // 240.0.0.0/4 (reserved / broadcast, incl. 255.255.255.255/32)
        )

    /**
     * 开启「允许局域网访问」时从默认路由中扣除的网段：
     * - RFC1918 私网（10.0.0.0/8、172.16.0.0/12、192.168.0.0/16）
     * - 链路本地 / 组播 / 广播及保留不可路由网段（0.0.0.0/8、127.0.0.0/8、169.254.0.0/16、224.0.0.0/4、240.0.0.0/4），
     *   保证拆分出的每个最小 CIDR 均可直接通过 [isReservedNonRoutableCidr] 校验而不误丢公网路由。
     */
    private val LAN_BYPASS_EXCLUDED_RANGES =
        listOf(
            Ipv4Range(0x00000000L, 0x00FFFFFFL), // 0.0.0.0/8
            Ipv4Range(0x0A000000L, 0x0AFFFFFFL), // 10.0.0.0/8 (RFC1918)
            Ipv4Range(0x7F000000L, 0x7FFFFFFFL), // 127.0.0.0/8 (loopback)
            Ipv4Range(0xA9FE0000L, 0xA9FEFFFFL), // 169.254.0.0/16 (link-local)
            Ipv4Range(0xAC100000L, 0xAC1FFFFFL), // 172.16.0.0/12 (RFC1918)
            Ipv4Range(0xC0A80000L, 0xC0A8FFFFL), // 192.168.0.0/16 (RFC1918)
            Ipv4Range(0xE0000000L, 0xEFFFFFFFL), // 224.0.0.0/4 (multicast)
            Ipv4Range(0xF0000000L, 0xFFFFFFFFL), // 240.0.0.0/4 (reserved & 255.255.255.255/32 broadcast)
        )

    /**
     * 将默认路由（`0.0.0.0/0`、`0.0.0.0/1` 或 `128.0.0.0/1`）扣除局域网与保留网段，
     * 拆分为最小不重叠的 IPv4 CIDR 列表（纯 JVM，兼容 Android API 24+）。
     */
    internal fun subtractLanRanges(defaultCidr: String): List<String> {
        val parsed = ClashRouteGenerator.parseNormalizedCidr(defaultCidr) ?: return emptyList()
        return subtractLanRanges(parsed).map { it.format() }
    }

    internal fun subtractLanRanges(defaultCidr: ParsedCidr): List<ParsedCidr> {
        val result = ArrayList<ParsedCidr>(48)
        subtractLanRangesInto(defaultCidr, result)
        return result
    }

    private fun subtractLanRangesInto(
        defaultCidr: ParsedCidr,
        out: MutableCollection<ParsedCidr>,
    ) {
        val baseStart = defaultCidr.networkAddr
        val prefixLen = defaultCidr.prefixLen
        val hostMask = if (prefixLen == 32) 0L else (1L shl (32 - prefixLen)) - 1L
        val baseEnd = baseStart or hostMask

        var cursor = baseStart
        for (excluded in LAN_BYPASS_EXCLUDED_RANGES) {
            if (excluded.end < baseStart || excluded.start > baseEnd) continue
            val exStart = maxOf(excluded.start, baseStart)
            val exEnd = minOf(excluded.end, baseEnd)
            if (exStart > cursor) {
                appendMinimalCidrs(cursor, exStart - 1L, out)
            }
            val nextCursor = exEnd + 1L
            if (nextCursor > cursor) {
                cursor = nextCursor
            }
        }
        if (cursor <= baseEnd) {
            appendMinimalCidrs(cursor, baseEnd, out)
        }
    }

    private fun appendMinimalCidrs(
        rangeStart: Long,
        rangeEnd: Long,
        out: MutableCollection<ParsedCidr>,
    ) {
        var current = rangeStart
        while (current <= rangeEnd) {
            val maxSizeByAlignment =
                if (current == 0L) {
                    1L shl 32
                } else {
                    current and -current
                }
            val remaining = rangeEnd - current + 1L
            var blockSize = maxSizeByAlignment
            while (blockSize > remaining) {
                blockSize = blockSize ushr 1
            }
            val hostBits = java.lang.Long.numberOfTrailingZeros(blockSize)
            val prefixLen = 32 - hostBits
            out.add(ParsedCidr(current, prefixLen))
            current += blockSize
        }
    }

    private const val MIN_PEER_PREFIX_LENGTH = 8

    /**
     * 校验远端对等节点通告的二进制 [ParsedCidr] 是否安全可下发：
     * - 拒绝前缀长度 < 8 的默认/拆分默认或过宽路由（如 0.0.0.0/0、0.0.0.0/1、128.0.0.0/1），
     *   仅当 [allowDefaultRoute] 为 true 时放行默认（/0）与拆分默认（/1）路由；
     * - 拒绝与保留/不可路由网段重叠的前缀（0.0.0.0/8、127.0.0.0/8、169.254.0.0/16、224.0.0.0/4、240.0.0.0/4）。
     */
    internal fun isSafePeerProxyCidr(
        cidr: ParsedCidr,
        allowDefaultRoute: Boolean = false,
    ): Boolean {
        if (cidr.prefixLen < MIN_PEER_PREFIX_LENGTH) {
            return allowDefaultRoute && isDefaultRouteCidr(cidr)
        }
        return !overlapsReservedNonRoutable(cidr.networkAddr, cidr.prefixLen)
    }

    /**
     * 校验远端对等节点通告的 CIDR 字符串是否安全可下发（文本入口，解析一次后委托给二进制校验）。
     */
    internal fun isSafePeerProxyCidr(
        cidr: String,
        allowDefaultRoute: Boolean = false,
    ): Boolean {
        val parsed = ClashRouteGenerator.parseNormalizedCidr(cidr) ?: return false
        return isSafePeerProxyCidr(parsed, allowDefaultRoute)
    }

    /**
     * 判断二进制 [ParsedCidr] 是否属于保留不可路由 IPv4 网段
     *（0.0.0.0/8、127.0.0.0/8、169.254.0.0/16、224.0.0.0/4、240.0.0.0/4）。
     * 默认路由（0.0.0.0/0）与拆分默认路由（0.0.0.0/1、128.0.0.0/1）返回 false，
     * 以便已授权的出口节点或手动路由正常下发至 TUN。
     */
    internal fun isReservedNonRoutableCidr(cidr: ParsedCidr): Boolean {
        if (isDefaultRouteCidr(cidr)) return false
        return overlapsReservedNonRoutable(cidr.networkAddr, cidr.prefixLen)
    }

    /**
     * 判断规范化 CIDR 字符串是否属于非法的或保留不可路由 IPv4 网段。
     */
    internal fun isReservedNonRoutableCidr(cidr: String): Boolean {
        val parsed = ClashRouteGenerator.parseNormalizedCidr(cidr) ?: return true
        return isReservedNonRoutableCidr(parsed)
    }

    private fun overlapsReservedNonRoutable(
        network: Long,
        prefixLen: Int,
    ): Boolean {
        val hostMask = if (prefixLen == 32) 0L else (1L shl (32 - prefixLen)) - 1L
        val end = network or hostMask
        return RESERVED_NON_ROUTABLE_RANGES.any { range ->
            network <= range.end && range.start <= end
        }
    }

    internal fun matchesExitNode(
        route: Route,
        exitNodeIndex: ExitNodeIndex,
    ): Boolean {
        if (exitNodeIndex.isEmpty()) return false
        val inet = route.ipv4Addr ?: return false
        val rawAddr = inet.address?.addr ?: return false
        val addr = rawAddr and 0xFFFFFFFFL
        if (exitNodeIndex.containsIp(addr)) return true
        return exitNodeIndex.containsHostCidr(addr, inet.networkLength)
    }

    internal fun matchesExitNode(
        route: Route,
        exitNodes: Set<String>,
    ): Boolean = matchesExitNode(route, ExitNodeIndex.from(exitNodes))

    internal fun isDefaultRouteCidr(cidr: ParsedCidr): Boolean = cidr.prefixLen == 0 || cidr.prefixLen == 1

    internal fun isDefaultRouteCidr(normalizedCidr: String): Boolean =
        normalizedCidr == "0.0.0.0/0" || normalizedCidr == "0.0.0.0/1" || normalizedCidr == "128.0.0.0/1"

    internal fun parseTargetCidr(raw: String): ParsedCidr? = ClashRouteGenerator.parseNormalizedCidr(extractTargetCidr(raw))

    internal fun normalizeTargetCidr(raw: String): String? = parseTargetCidr(raw)?.format()

    internal fun isSafeRemoteSubnetCidr(cidr: ParsedCidr): Boolean =
        !isDefaultRouteCidr(cidr) &&
            isSafePeerProxyCidr(cidr, allowDefaultRoute = false)

    internal fun isSafeRemoteSubnetCidr(normalizedCidr: String): Boolean {
        val parsed = ClashRouteGenerator.parseNormalizedCidr(normalizedCidr) ?: return false
        return isSafeRemoteSubnetCidr(parsed)
    }

    /**
     * 判断远端对等节点是否通告了默认路由（`0.0.0.0/0`）或拆分默认路由（`0.0.0.0/1`、`128.0.0.0/1`），
     * 复用与 [plan] 一致的 `extractTargetCidr` 与二进制前缀长度校验（`0` 或 `1`）。
     */
    internal fun isExitCapableRoute(route: Route): Boolean =
        route.proxyCidrs.any { proxy ->
            val parsed = parseTargetCidr(proxy) ?: return@any false
            isDefaultRouteCidr(parsed)
        }

    /**
     * 校验出口节点 IPv4 字符串是否合法且非全零地址，确保写入 `NetworkConfig.exitNodes` 后
     * EasyTier 核心 TOML 解析 `Vec<IpAddr>` 不会失败。
     */
    internal fun isValidExitNodeIpv4(ip: String): Boolean {
        val parsed = ClashRouteGenerator.parseIpv4(ip.trim()) ?: return false
        return parsed != 0L
    }

    /**
     * 解析子网代理目标网段：若为 `"192.168.1.0/24->10.20.30.0/24"` NAT 映射写法，
     * 本机访问远端子网实际发往映射后的目标网段 `10.20.30.0/24`。
     */
    internal fun extractTargetCidr(raw: String): String {
        val trimmed = raw.trim()
        if ("->" !in trimmed) return trimmed
        val mapped = trimmed.substringAfter("->").trim()
        return mapped.ifEmpty { trimmed.substringBefore("->").trim() }
    }
}
