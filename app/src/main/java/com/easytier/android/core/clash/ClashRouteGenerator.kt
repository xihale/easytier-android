package com.easytier.android.core.clash

import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod

/**
 * 归一化后的 IPv4 CIDR 二进制表示（[networkAddr] 为无符号 32 位网络地址，主机位已归零）。
 */
internal data class ParsedCidr(
    val networkAddr: Long,
    val prefixLen: Int,
) : Comparable<ParsedCidr> {
    override fun compareTo(other: ParsedCidr): Int {
        val addrCmp = networkAddr.compareTo(other.networkAddr)
        return if (addrCmp != 0) addrCmp else prefixLen.compareTo(other.prefixLen)
    }

    /** 仅格式化网络地址部分（如 `"10.144.144.0"`），供 `VpnService.Builder.addRoute(String, Int)` 直接使用。 */
    fun formatNetworkAddress(): String = ClashRouteGenerator.formatIpv4(networkAddr)

    fun format(): String = "${formatNetworkAddress()}/$prefixLen"

    /** 打包为单个 64 位整数（高 32 位为网络地址，低 8 位为前缀长度），用于 Intent 零字符串透传。 */
    fun pack(): Long = ((networkAddr and 0xFFFFFFFFL) shl 8) or (prefixLen.toLong() and 0xFFL)

    companion object {
        fun of(
            addr: Long,
            prefixLen: Int,
        ): ParsedCidr {
            require(prefixLen in 0..32) { "Invalid IPv4 prefix length: $prefixLen" }
            val mask = (0xFFFFFFFFL shl (32 - prefixLen)) and 0xFFFFFFFFL
            return ParsedCidr((addr and 0xFFFFFFFFL) and mask, prefixLen)
        }

        fun unpack(packed: Long): ParsedCidr? {
            if ((packed ushr 40) != 0L) return null
            val prefixLen = (packed and 0xFFL).toInt()
            if (prefixLen !in 0..32) return null
            val rawAddr = (packed ushr 8) and 0xFFFFFFFFL
            return of(rawAddr, prefixLen)
        }
    }
}

/**
 * Clash 路由片段生成器：把 EasyTier 虚拟网的网段导流到本机 SOCKS5 监听端口。
 *
 * 典型用法：手机开 EasyTier 并开启 SOCKS5（可关闭系统 VPN），把生成的
 * proxies + rules 片段合并进 Clash 配置，访问虚拟网网段的流量即自动走 EasyTier。
 */
object ClashRouteGenerator {
    /** 片段中 SOCKS5 代理的名称。 */
    const val PROXY_NAME = "EasyTier"

    /**
     * 从运行实例与已保存配置收集虚拟网段：
     * - 运行实例：本机与全部路由的虚拟 IP，以及路由携带的代理网段
     * - 已保存配置：手动指定的虚拟 IP（dhcp=false）与代理网段（"cidr" 或 "cidr->mapped"）
     * 全部归一化为网络地址 CIDR，去重后按网段起始地址排序。
     */
    fun collectCidrs(
        running: Collection<NetworkInstanceRunningInfo>,
        saved: List<NetworkConfig>,
    ): List<String> {
        val unique = HashSet<ParsedCidr>()
        running.forEach { info ->
            normalizeInet(info.myNodeInfo?.virtualIpv4)?.let(unique::add)
            info.routes.forEach { route ->
                normalizeInet(route.ipv4Addr)?.let { peer ->
                    if (TunRoutePlanner.isSafePeerProxyCidr(peer, allowDefaultRoute = false)) {
                        unique.add(peer)
                    }
                }
                route.proxyCidrs.forEach { proxy ->
                    TunRoutePlanner.parseTargetCidr(proxy)?.let { cidr ->
                        if (TunRoutePlanner.isSafePeerProxyCidr(cidr, allowDefaultRoute = false)) {
                            unique.add(cidr)
                        }
                    }
                }
            }
        }
        saved.forEach { config ->
            if (!config.dhcp) {
                config.virtualIpv4
                    ?.takeIf { it.isNotBlank() }
                    ?.let { rawIp ->
                        val len = config.networkLength
                        if (len in 0..32) {
                            parseIpv4(rawIp)?.let { addr -> unique.add(ParsedCidr.of(addr, len)) }
                        }
                    }
            }
            config.proxyCidrs.forEach { parseNormalizedCidr(it)?.let(unique::add) }
        }
        return unique.sorted().map { it.format() }
    }

    /**
     * 收集 Magic DNS 后缀：只取开启 Magic DNS 的已保存配置，后缀规则与
     * [TomlGenerator.effectiveDnsZone] 完全一致（显式 tld_dns_zone 优先，否则网络名）。
     * 每个网络的「主机名.后缀」都要单独导流，多网络时后缀可能各不相同。
     */
    fun collectDnsZones(saved: List<NetworkConfig>): List<String> =
        saved
            .filter { it.enableMagicDns }
            .map { TomlGenerator.effectiveDnsZone(it) }
            .distinct()
            .sorted()

    /**
     * 归一化 CIDR：主机位归零（"10.147.0.3/24" → "10.147.0.0/24"），
     * 容忍 "cidr->mapped" 映射写法（取箭头前网段）；非法输入返回 null。
     */
    fun normalizeCidr(raw: String): String? = parseNormalizedCidr(raw)?.format()

    internal fun parseNormalizedCidr(raw: String): ParsedCidr? {
        val cidr = raw.trim().substringBefore("->").trim()
        val slash = cidr.indexOf('/')
        if (slash <= 0) return null
        val addr = parseIpv4(cidr.take(slash)) ?: return null
        val len =
            cidr
                .substring(slash + 1)
                .trim()
                .toIntOrNull()
                ?.takeIf { it in 0..32 } ?: return null
        return ParsedCidr.of(addr, len)
    }

    internal fun normalizeInet(inet: Ipv4Inet?): ParsedCidr? {
        val rawAddr = inet?.address?.addr ?: return null
        val len = inet.networkLength.toInt().takeIf { inet.networkLength in 0L..32L } ?: return null
        return ParsedCidr.of(rawAddr, len)
    }

    /**
     * 生成可合并进 Clash 配置的 proxies + rules 片段。
     *
     * rules 全部来自真实配置（运行实例 / 已保存网络的网段与 Magic DNS 后缀），
     * 未检测到网段时不虚构任何 IP，调用方据此展示空态提示。
     *
     * [dnsZones] 为各网络的 Magic DNS 后缀（如 "xlan"），生成 DOMAIN-SUFFIX 规则：
     * 只发 IP-CIDR 时，「主机名.后缀」在 Clash 侧会先被自己的 DNS 解析、按公网地址
     * 走默认策略，导致 Magic DNS 的主机名访问不到虚拟网。
     */
    fun generate(
        port: Int,
        cidrs: List<String>,
        dnsZones: List<String> = emptyList(),
    ): String =
        buildString {
            appendLine("proxies:")
            appendLine("  - name: $PROXY_NAME")
            appendLine("    type: socks5")
            appendLine("    server: 127.0.0.1")
            appendLine("    port: $port")
            appendLine("    udp: true")
            appendLine()
            appendLine("rules:")
            dnsZones.forEach { appendLine("  - DOMAIN-SUFFIX,$it,$PROXY_NAME") }
            cidrs.forEach { appendLine("  - IP-CIDR,$it,$PROXY_NAME,no-resolve") }
        }.trimEnd()

    /** 从已保存网络配置提取全部底层端点 host，生成 DIRECT 规则（IP → IP-CIDR，域名 → DOMAIN）。 */
    @JvmStatic
    fun buildDirectRules(saved: List<NetworkConfig>): String {
        val hosts = sortedSetOf<String>()
        saved.forEach { config ->
            val urls =
                buildList {
                    when (config.networkingMethod) {
                        NetworkingMethod.Manual -> addAll(config.peerUrls)
                        NetworkingMethod.PublicServer -> config.publicServerUrl?.let { add(it) }
                        NetworkingMethod.Standalone -> Unit
                    }
                }
            urls.forEach { url -> extractHost(url)?.let { hosts.add(it) } }
        }
        if (hosts.isEmpty()) return ""
        return hosts.joinToString("\n") { host ->
            if (parseIpv4(host) != null) {
                "IP-CIDR,$host/32,DIRECT,no-resolve"
            } else {
                "DOMAIN,$host,DIRECT"
            }
        }
    }

    /**
     * 从 scheme://[userinfo@]host[:port][/path] 提取并严格校验 host：
     * 仅接受合法 IPv4（跳过通配地址 0.0.0.0）或 ASCII RFC 1123 域名，
     * 拒绝控制字符、换行、逗号、空白、IPv6 字面量及 YAML 语法字符。
     */
    @JvmStatic
    fun extractHost(url: String): String? {
        if (url.any { it == '\r' || it == '\n' || it.code < 0x20 || it.code == 0x7F }) return null
        val raw = url.trim().substringBefore('#')
        if (raw.isEmpty()) return null
        val authority =
            raw
                .substringAfter("://", raw)
                .substringBefore('/')
                .substringBefore('?')
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        val colonIdx = hostPort.lastIndexOf(':')
        val host =
            if (colonIdx >= 0) {
                val portStr = hostPort.substring(colonIdx + 1)
                if (portStr.isEmpty() || !portStr.all { it in '0'..'9' }) return null
                val port = portStr.toIntOrNull()
                if (port == null || port !in 1..65535) return null
                hostPort.substring(0, colonIdx)
            } else {
                hostPort
            }
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        val ipv4 = parseIpv4(host)
        if (ipv4 != null) {
            return if (ipv4 == 0L) null else host
        }
        return host.takeIf(::isValidRfc1123Hostname)
    }

    private fun isValidRfc1123Hostname(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (host.startsWith('.') || host.endsWith('.')) return false
        val labels = host.split('.')
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return false
            if (label.first() == '-' || label.last() == '-') return false
            for (ch in label) {
                val valid = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '-'
                if (!valid) return false
            }
        }
        if (labels.last().all { it in '0'..'9' }) return false
        return true
    }

    /** 点分十进制 → 无符号 32 位（Long 承载）；非法返回 null。 */
    internal fun parseIpv4(dotted: String): Long? {
        var start = 0
        var end = dotted.length - 1
        while (start <= end && dotted[start].isWhitespace()) start++
        while (end >= start && dotted[end].isWhitespace()) end--
        if (start > end) return null

        var v = 0L
        var octets = 0
        var octet = 0
        var hasDigit = false

        for (i in start..end) {
            val ch = dotted[i]
            if (ch == '.') {
                if (!hasDigit || octets >= 3) return null
                v = (v shl 8) or octet.toLong()
                octets++
                octet = 0
                hasDigit = false
            } else if (ch in '0'..'9') {
                octet = octet * 10 + (ch - '0')
                if (octet > 255) return null
                hasDigit = true
            } else {
                return null
            }
        }
        if (!hasDigit || octets != 3) return null
        return (v shl 8) or octet.toLong()
    }

    internal fun formatIpv4(v: Long): String = "${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}"
}
