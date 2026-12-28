package com.easytier.android.core.validation

import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod

/**
 * 纯 Kotlin 网络配置校验器（无 Android 框架依赖，可直接运行于 JVM 单元测试）。
 *
 * 负责：
 * - 保存前整表校验（名称、静态 IPv4/前缀、端口转发、数值范围、各列表项格式）
 * - 6 个 [com.easytier.android.ui.components.StringListEditor] 的单条格式校验
 * - 字段 key 与所属 Tab 索引的统一映射
 */
object ConfigValidator {
    const val NETWORK_NAME = "network_name"
    const val DHCP = "dhcp"
    const val VIRTUAL_IPV4 = "virtual_ipv4"
    const val NETWORK_LENGTH = "network_length"
    const val PUBLIC_SERVER_URL = "public_server_url"
    const val PEER_URLS = "peer_urls"
    const val ENABLE_EXIT_NODE = "enable_exit_node"

    const val MTU = "mtu"
    const val LISTENER_URLS = "listener_urls"
    const val PROXY_CIDRS = "proxy_cidrs"
    const val ROUTES = "routes"
    const val EXCLUDED_PEER_SUBNETS = "excluded_peer_subnets"
    const val RELAY_WHITELIST = "relay_whitelist"
    const val EXIT_NODES = "exit_nodes"
    const val RECV_BPS_LIMIT = "recv_bps_limit"

    const val MTU_MIN = 400
    const val MTU_MAX = 1380
    const val PREFIX_LEN_MIN = 0
    const val PREFIX_LEN_MAX = 32
    const val PORT_MIN = 1
    const val PORT_MAX = 65535

    private val PF_KEY_REGEX = Regex("^pf\\.(\\d+)\\.(bind_ip|bind_port|dst_ip|dst_port)$")
    private val SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")
    private val DOMAIN_LABEL_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
    private val RELAY_WHITELIST_ENTRY_REGEX = Regex("^[A-Za-z0-9._*?:-]+$")

    fun pfBindIp(index: Int): String = "pf.$index.bind_ip"

    fun pfBindPort(index: Int): String = "pf.$index.bind_port"

    fun pfDstIp(index: Int): String = "pf.$index.dst_ip"

    fun pfDstPort(index: Int): String = "pf.$index.dst_port"

    /** 解析端口转发字段 key，返回 `(行下标, 子字段名)`；非端口转发 key 返回 null。 */
    fun parsePortForwardKey(fieldKey: String): Pair<Int, String>? {
        val match = PF_KEY_REGEX.matchEntire(fieldKey) ?: return null
        val index = match.groupValues[1].toIntOrNull() ?: return null
        return index to match.groupValues[2]
    }

    /** 根据字段 key 返回所属编辑页 Tab 索引：0=Basic，1=Advanced，2=PortForward。 */
    fun tabIndexForField(fieldKey: String): Int =
        when {
            fieldKey == NETWORK_NAME ||
                fieldKey == DHCP ||
                fieldKey == VIRTUAL_IPV4 ||
                fieldKey == NETWORK_LENGTH ||
                fieldKey == PUBLIC_SERVER_URL ||
                fieldKey == PEER_URLS ||
                fieldKey == ENABLE_EXIT_NODE -> 0

            fieldKey == MTU ||
                fieldKey == LISTENER_URLS ||
                fieldKey == PROXY_CIDRS ||
                fieldKey == ROUTES ||
                fieldKey == EXCLUDED_PEER_SUBNETS ||
                fieldKey == RELAY_WHITELIST ||
                fieldKey == EXIT_NODES ||
                fieldKey == RECV_BPS_LIMIT -> 1

            fieldKey.startsWith("pf.") -> 2

            else -> 0
        }

    /** 字段在 UI 中的稳定排序键，确保多错误时优先定位最靠前的 Tab 和字段。 */
    fun fieldSortOrder(fieldKey: String): Pair<Int, Int> {
        val tab = tabIndexForField(fieldKey)
        val withinTab =
            when (fieldKey) {
                NETWORK_NAME -> {
                    0
                }

                DHCP -> {
                    1
                }

                VIRTUAL_IPV4 -> {
                    2
                }

                NETWORK_LENGTH -> {
                    3
                }

                PUBLIC_SERVER_URL -> {
                    4
                }

                PEER_URLS -> {
                    5
                }

                ENABLE_EXIT_NODE -> {
                    6
                }

                MTU -> {
                    0
                }

                LISTENER_URLS -> {
                    1
                }

                ROUTES -> {
                    2
                }

                EXCLUDED_PEER_SUBNETS -> {
                    3
                }

                RELAY_WHITELIST -> {
                    4
                }

                PROXY_CIDRS -> {
                    5
                }

                EXIT_NODES -> {
                    6
                }

                RECV_BPS_LIMIT -> {
                    7
                }

                else -> {
                    val pf = parsePortForwardKey(fieldKey)
                    if (pf != null) {
                        val subOrder =
                            when (pf.second) {
                                "bind_ip" -> 0
                                "bind_port" -> 1
                                "dst_ip" -> 2
                                "dst_port" -> 3
                                else -> 4
                            }
                        pf.first * 10 + subOrder
                    } else {
                        Int.MAX_VALUE
                    }
                }
            }
        return tab to withinTab
    }

    /**
     * 校验完整 [NetworkConfig]，返回按 Tab / 字段顺序排列的错误映射（空 Map 表示全部合法）。
     *
     * @param existingNetworkNames 其他已保存网络的名称集合（已排除当前网络自身）。
     */
    fun validate(
        config: NetworkConfig,
        existingNetworkNames: Set<String> = emptySet(),
    ): Map<String, ValidationError> {
        val errors = LinkedHashMap<String, ValidationError>()

        // --- Tab 0: Basic ---
        val trimmedName = config.networkName.trim()
        when {
            trimmedName.isBlank() -> {
                errors[NETWORK_NAME] = ValidationError.EmptyNetworkName
            }

            trimmedName in existingNetworkNames -> {
                errors[NETWORK_NAME] = ValidationError.DuplicateNetworkName(trimmedName)
            }
        }

        if (config.dhcp) {
            if (config.networkingMethod == NetworkingMethod.Standalone) {
                errors[DHCP] = ValidationError.StandaloneDhcpNotAllowed
            }
        } else {
            val ip = config.virtualIpv4?.trim().orEmpty()
            when {
                ip.isEmpty() -> errors[VIRTUAL_IPV4] = ValidationError.EmptyVirtualIpv4
                !isValidIpv4(ip) -> errors[VIRTUAL_IPV4] = ValidationError.InvalidIpv4
            }
            if (config.networkLength !in PREFIX_LEN_MIN..PREFIX_LEN_MAX) {
                errors[NETWORK_LENGTH] =
                    ValidationError.NumberOutOfRange(
                        PREFIX_LEN_MIN.toLong(),
                        PREFIX_LEN_MAX.toLong(),
                    )
            }
        }

        when (config.networkingMethod) {
            NetworkingMethod.PublicServer -> {
                val url = config.publicServerUrl?.trim().orEmpty()
                when {
                    url.isEmpty() -> errors[PUBLIC_SERVER_URL] = ValidationError.EmptyPublicServerUrl
                    !isValidUri(url) -> errors[PUBLIC_SERVER_URL] = ValidationError.InvalidPublicServerUrl
                }
            }

            NetworkingMethod.Manual -> {
                if (config.peerUrls.any { !isValidUri(it) }) {
                    errors[PEER_URLS] = ValidationError.InvalidPeerUrl
                }
            }

            NetworkingMethod.Standalone -> {}
        }

        // --- Tab 1: Advanced ---
        config.mtu?.let { mtu ->
            if (mtu !in MTU_MIN..MTU_MAX) {
                errors[MTU] = ValidationError.NumberOutOfRange(MTU_MIN.toLong(), MTU_MAX.toLong())
            }
        }

        if (config.listenerUrls.any { !isValidUri(it) }) {
            errors[LISTENER_URLS] = ValidationError.InvalidListenerUrl
        }

        if (config.enableManualRoutes == true && config.routes.orEmpty().any { !isValidCidr(it) }) {
            errors[ROUTES] = ValidationError.InvalidCidr
        }

        if (config.excludedPeerSubnets.any { !isValidExcludedPeerSubnet(it) }) {
            errors[EXCLUDED_PEER_SUBNETS] = ValidationError.InvalidExcludedPeerSubnet
        }

        if (
            config.enableRelayNetworkWhitelist == true &&
            config.relayNetworkWhitelist.orEmpty().any { !isValidRelayWhitelistEntry(it) }
        ) {
            errors[RELAY_WHITELIST] = ValidationError.InvalidWhitelistEntry
        }

        if (config.proxyCidrs.any { !isValidProxyCidr(it) }) {
            errors[PROXY_CIDRS] = ValidationError.InvalidProxyCidr
        }

        if (config.exitNodes.orEmpty().any { !isValidExitNodeIp(it) }) {
            errors[EXIT_NODES] = ValidationError.InvalidIpAddress
        }

        if (config.enableExitNode == true && config.exitNodes.orEmpty().any { it.isNotBlank() }) {
            errors[ENABLE_EXIT_NODE] = ValidationError.ExitNodeConflict
        }

        config.instanceRecvBpsLimit?.let { bps ->
            if (bps < 0L) {
                errors[RECV_BPS_LIMIT] = ValidationError.NumberOutOfRange(0L, Long.MAX_VALUE)
            }
        }

        // --- Tab 2: Port Forwarding ---
        config.portForwards.forEachIndexed { index, pf ->
            val bindIp = pf.bindIp.trim()
            when {
                bindIp.isEmpty() -> errors[pfBindIp(index)] = ValidationError.EmptyBindIp
                !isValidSocketHostIp(bindIp) -> errors[pfBindIp(index)] = ValidationError.InvalidBindIp
            }
            if (pf.bindPort !in PORT_MIN..PORT_MAX) {
                errors[pfBindPort(index)] = ValidationError.InvalidPort
            }
            val dstIp = pf.dstIp.trim()
            when {
                dstIp.isEmpty() -> errors[pfDstIp(index)] = ValidationError.EmptyDstIp
                !isValidSocketHostIp(dstIp) -> errors[pfDstIp(index)] = ValidationError.InvalidDstIp
            }
            if (pf.dstPort !in PORT_MIN..PORT_MAX) {
                errors[pfDstPort(index)] = ValidationError.InvalidPort
            }
        }

        return errors
    }

    /** 严格 IPv4 点分十进制校验（0..255，禁止多余前导零）。 */
    fun isValidIpv4(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val parts = s.split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return false
            if (part.length > 1 && part[0] == '0') return false
            if (!part.all { it in '0'..'9' }) return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
        }
        return true
    }

    /** RFC 4291 / 5952 IPv6 地址校验（支持 `::` 压缩及 IPv4 映射后缀）。 */
    fun isValidIpv6(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return false
        if (!s.contains(':')) return false
        if (s.contains(":::")) return false

        val doubleColonParts = s.split("::")
        if (doubleColonParts.size > 2) return false
        val hasCompression = doubleColonParts.size == 2

        fun parseGroups(
            segment: String,
            allowIpv4Tail: Boolean,
        ): Int? {
            if (segment.isEmpty()) return 0
            val tokens = segment.split(':')
            var count = 0
            for (i in tokens.indices) {
                val token = tokens[i]
                if (token.isEmpty()) return null
                if (token.contains('.')) {
                    if (!allowIpv4Tail || i != tokens.lastIndex) return null
                    if (!isValidIpv4(token)) return null
                    count += 2
                } else {
                    if (token.length > 4 || !token.all { it.isHexDigit() }) return null
                    count += 1
                }
            }
            return count
        }

        val leftCount = parseGroups(doubleColonParts[0], allowIpv4Tail = !hasCompression) ?: return false
        val rightCount =
            if (hasCompression) {
                parseGroups(doubleColonParts[1], allowIpv4Tail = true) ?: return false
            } else {
                0
            }
        val totalGroups = leftCount + rightCount
        return if (hasCompression) totalGroups < 8 else totalGroups == 8
    }

    /** 合法 IPv4 或 IPv6 地址。 */
    fun isValidIp(raw: String): Boolean {
        val s = raw.trim()
        return isValidIpv4(s) || isValidIpv6(s)
    }

    /** 出口节点 IP 校验：与 [TunRoutePlanner.isValidExitNodeIpv4] 保持一致，仅接受合法非零 IPv4 地址。 */
    fun isValidExitNodeIp(raw: String): Boolean = TunRoutePlanner.isValidExitNodeIpv4(raw)

    /** 端口转发 bind_ip / dst_ip：接受 IPv4 或方括号包裹的 IPv6（可直接拼 `:port`）。 */
    fun isValidSocketHostIp(raw: String): Boolean {
        val s = raw.trim()
        if (isValidIpv4(s)) return true
        if (s.startsWith("[") && s.endsWith("]")) {
            return isValidIpv6(s.substring(1, s.length - 1))
        }
        return false
    }

    /** CIDR 校验（IPv4 `/0..32` 或 IPv6 `/0..128`）。 */
    fun isValidCidr(raw: String): Boolean {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash <= 0 || slash != s.lastIndexOf('/')) return false
        val ipPart = s.substring(0, slash)
        val prefixPart = s.substring(slash + 1)
        if (prefixPart.isEmpty() || !prefixPart.all { it in '0'..'9' }) return false
        if (prefixPart.length > 1 && prefixPart[0] == '0') return false
        val prefix = prefixPart.toIntOrNull() ?: return false
        return when {
            isValidIpv4(ipPart) -> prefix in 0..32
            isValidIpv6(ipPart) -> prefix in 0..128
            else -> false
        }
    }

    /** 排除的对端子网 CIDR 校验：必须可归一化为非默认、非保留的合法 IPv4 远端子网（前缀 /8../32）。 */
    fun isValidExcludedPeerSubnet(raw: String): Boolean {
        val normalized = TunRoutePlanner.normalizeTargetCidr(raw) ?: return false
        return TunRoutePlanner.isSafeRemoteSubnetCidr(normalized)
    }

    /** 代理网段校验：单个 CIDR，或同地址族的 `cidr->mapped_cidr` 映射。 */
    fun isValidProxyCidr(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val arrowIdx = s.indexOf("->")
        if (arrowIdx < 0) return isValidCidr(s)
        // 仅允许单个 "->"
        if (s.indexOf("->", arrowIdx + 2) >= 0) return false
        val src = s.substring(0, arrowIdx).trim()
        val dst = s.substring(arrowIdx + 2).trim()
        if (!isValidCidr(src) || !isValidCidr(dst)) return false
        val srcIsV4 = isValidIpv4(src.substringBefore('/'))
        val dstIsV4 = isValidIpv4(dst.substringBefore('/'))
        return srcIsV4 == dstIsV4
    }

    /**
     * 节点 / 监听 URL 校验：`<scheme>://<host>[:<port>][/<path>]`。
     * 要求合法 scheme、非空合法主机（IPv4 / `[IPv6]` / 域名）、可选合法端口 `1..65535`，不含空白字符。
     */
    fun isValidUri(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return false
        val sepIdx = s.indexOf("://")
        if (sepIdx <= 0) return false
        val scheme = s.substring(0, sepIdx)
        if (!SCHEME_REGEX.matches(scheme)) return false
        val afterScheme = s.substring(sepIdx + 3)
        if (afterScheme.isEmpty()) return false

        val authority = afterScheme.substringBefore('/')
        if (authority.isEmpty()) return false

        val host: String
        val portStr: String?
        if (authority.startsWith("[")) {
            val closeIdx = authority.indexOf(']')
            if (closeIdx <= 1) return false
            host = authority.substring(1, closeIdx)
            if (!isValidIpv6(host)) return false
            val remainder = authority.substring(closeIdx + 1)
            portStr =
                when {
                    remainder.isEmpty() -> null
                    remainder.startsWith(":") -> remainder.substring(1)
                    else -> return false
                }
        } else {
            val colonIdx = authority.lastIndexOf(':')
            if (colonIdx >= 0) {
                // 不允许未加方括号的多个冒号
                if (authority.indexOf(':') != colonIdx) return false
                host = authority.substring(0, colonIdx)
                portStr = authority.substring(colonIdx + 1)
            } else {
                host = authority
                portStr = null
            }
            if (!isValidHostOrIpv4(host)) return false
        }

        if (portStr != null) {
            if (portStr.isEmpty() || !portStr.all { it in '0'..'9' }) return false
            val port = portStr.toIntOrNull() ?: return false
            if (port !in PORT_MIN..PORT_MAX) return false
        }
        return true
    }

    /** 中继白名单条目校验：精确网络名称、通配符模式（如 `*`、`my-net-*`）或合法 CIDR（如 `172.16.0.0/12`）。 */
    fun isValidRelayWhitelistEntry(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() } || s.contains(',')) return false
        if (s.contains('/')) return isValidCidr(s)
        return RELAY_WHITELIST_ENTRY_REGEX.matches(s)
    }

    private fun isValidHostOrIpv4(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        // 全数字+点必须按严格 IPv4 校验，避免 999.999.1.1 混入域名分支
        if (host.all { it in '0'..'9' || it == '.' }) {
            return isValidIpv4(host)
        }
        val labels = host.trimEnd('.').split('.')
        if (labels.isEmpty()) return false
        return labels.all { label -> DOMAIN_LABEL_REGEX.matches(label) }
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

/** 领域校验错误码（纯 Kotlin，UI / ViewModel 层负责映射为本地化文案）。 */
sealed class ValidationError {
    data object EmptyNetworkName : ValidationError()

    data class DuplicateNetworkName(
        val name: String,
    ) : ValidationError()

    data object EmptyVirtualIpv4 : ValidationError()

    data object StandaloneDhcpNotAllowed : ValidationError()

    data object InvalidIpv4 : ValidationError()

    data class NumberOutOfRange(
        val min: Long,
        val max: Long,
    ) : ValidationError()

    data object EmptyPublicServerUrl : ValidationError()

    data object InvalidPublicServerUrl : ValidationError()

    data object InvalidPeerUrl : ValidationError()

    data object InvalidListenerUrl : ValidationError()

    data object InvalidProxyCidr : ValidationError()

    data object InvalidCidr : ValidationError()

    data object InvalidExcludedPeerSubnet : ValidationError()

    data object InvalidWhitelistEntry : ValidationError()

    data object InvalidIpAddress : ValidationError()

    data object ExitNodeConflict : ValidationError()

    data object EmptyBindIp : ValidationError()

    data object InvalidBindIp : ValidationError()

    data object EmptyDstIp : ValidationError()

    data object InvalidDstIp : ValidationError()

    data object InvalidPort : ValidationError()
}
