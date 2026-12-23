package com.easytier.android.core.toml

import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import org.tomlj.Toml
import org.tomlj.TomlParseResult
import org.tomlj.TomlTable

data class TomlParseOutput(
    val config: NetworkConfig,
    val warnings: List<String> = emptyList(),
)

/**
 * EasyTier TOML -> NetworkConfig 解析器（导入配置用）。
 *
 * 支持完整 TOML 结构（instance_name/[network_identity]/[[peer]]/[[proxy_network]]/
 * [flags]/[[port_forward]]/[vpn_portal_config]），未知 flags 保留原值。
 */
object TomlImporter {
    fun parse(tomlString: String): Result<NetworkConfig> = parseWithWarnings(tomlString).map { it.config }

    fun parseWithWarnings(tomlString: String): Result<TomlParseOutput> =
        runCatching {
            val toml = Toml.parse(tomlString)
            if (toml.hasErrors()) {
                throw IllegalArgumentException(
                    toml.errors().joinToString("\n") { "${it.position()}: ${it.message}" },
                )
            }
            val warnings = mutableListOf<String>()
            val identity = toml.getTable("network_identity")
            val peers =
                toml
                    .getArray("peer")
                    ?.let { arr ->
                        buildList(arr.size()) {
                            for (i in 0 until arr.size()) {
                                val uri = (arr.get(i) as? org.tomlj.TomlTable)?.getString("uri")
                                if (!uri.isNullOrBlank()) add(uri)
                            }
                        }
                    }.orEmpty()

            val ipv4 = toml.getString("ipv4")
            val (virtualIp, networkLen) = parseCidr(ipv4)

            val flags = toml.getTable("flags")
            val proxyNetworks =
                toml
                    .getArray("proxy_network")
                    ?.let { arr ->
                        buildList(arr.size()) {
                            for (i in 0 until arr.size()) {
                                val entryLabel = "proxy_network[${i + 1}]"
                                val t = arr.get(i) as? TomlTable
                                if (t == null) {
                                    warnings += "$entryLabel: expected a table"
                                    continue
                                }
                                val cidr = t.getString("cidr")?.trim()
                                if (cidr.isNullOrEmpty()) {
                                    warnings += "$entryLabel: missing or empty cidr"
                                    continue
                                }
                                if (hasDisallowedStructuredChars(cidr) || cidr.contains("->")) {
                                    warnings += "$entryLabel: invalid cidr"
                                    continue
                                }
                                val mapped = t.getString("mapped_cidr")?.trim()
                                if (mapped != null && (mapped.isEmpty() || hasDisallowedStructuredChars(mapped) || mapped.contains("->"))) {
                                    warnings += "$entryLabel: invalid mapped_cidr"
                                    continue
                                }
                                add(if (mapped != null) "$cidr->$mapped" else cidr)
                            }
                        }
                    }.orEmpty()

            val portForwards =
                toml
                    .getArray("port_forward")
                    ?.let { arr ->
                        buildList(arr.size()) {
                            for (i in 0 until arr.size()) {
                                val entryLabel = "port_forward[${i + 1}]"
                                val t = arr.get(i) as? TomlTable
                                if (t == null) {
                                    warnings += "$entryLabel: expected a table"
                                    continue
                                }
                                val bind = t.getString("bind_addr")?.trim()
                                if (bind.isNullOrEmpty()) {
                                    warnings += "$entryLabel: missing or empty bind_addr"
                                    continue
                                }
                                val dst = t.getString("dst_addr")?.trim()
                                if (dst.isNullOrEmpty()) {
                                    warnings += "$entryLabel: missing or empty dst_addr"
                                    continue
                                }
                                val proto = (t.getString("proto") ?: "tcp").trim()
                                val (bindIp, bindPort) = parseAddr(bind)
                                val (dstIp, dstPort) = parseAddr(dst)
                                val invalidFields =
                                    buildList {
                                        if (bindIp.isEmpty() || hasDisallowedStructuredChars(bindIp)) add("bind_addr")
                                        if (dstIp.isEmpty() || hasDisallowedStructuredChars(dstIp)) add("dst_addr")
                                        if (proto.isEmpty() || hasDisallowedStructuredChars(proto)) add("proto")
                                    }
                                if (invalidFields.isNotEmpty()) {
                                    warnings += "$entryLabel: invalid ${invalidFields.joinToString(", ")}"
                                    continue
                                }
                                add(
                                    PortForwardEntry(
                                        bindIp = bindIp,
                                        bindPort = bindPort,
                                        dstIp = dstIp,
                                        dstPort = dstPort,
                                        proto = proto,
                                    ),
                                )
                            }
                        }
                    }.orEmpty()

            val vpnPortal = toml.getTable("vpn_portal_config")
            val socks5Proxy = toml.getString("socks5_proxy")
            val clientCidr = vpnPortal?.getString("client_cidr")?.trim()
            val vpnPortalClientAddr =
                clientCidr
                    ?.substringBefore('/')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !hasDisallowedStructuredChars(it) }
                    ?: "10.126.126.0"
            val vpnPortalClientLen = clientCidr?.substringAfterLast('/')?.trim()?.toIntOrNull() ?: 24

            // 推断 networking method
            val networkingMethod =
                when {
                    peers.isEmpty() -> NetworkingMethod.Standalone
                    peers.size == 1 && isPublicServerUrl(peers[0]) -> NetworkingMethod.PublicServer
                    else -> NetworkingMethod.Manual
                }
            val baseConfig =
                NetworkConfig(
                    instanceId = null, // 导入的身份属于导出方安装，必须换新身份，避免两个客户端同 peer_id 互踢（null 保存时会生成并持久化新 UUID）
                    dhcp = toml.getBoolean("dhcp") ?: true,
                    virtualIpv4 = virtualIp,
                    networkLength = networkLen,
                    hostname = toml.getString("hostname"),
                    networkName =
                        identity?.getString("network_name")
                            ?: toml.getString("instance_name") ?: "default",
                    networkSecret = identity?.getString("network_secret"),
                    networkingMethod = networkingMethod,
                    publicServerUrl = if (networkingMethod == NetworkingMethod.PublicServer) peers.firstOrNull() else null,
                    peerUrls = if (networkingMethod == NetworkingMethod.Manual) peers else emptyList(),
                    proxyCidrs = proxyNetworks,
                    listenerUrls =
                        toml
                            .getArray("listeners")
                            ?.let { arr ->
                                buildList(arr.size()) {
                                    for (i in 0 until arr.size()) (arr.get(i) as? String)?.let(::add)
                                }
                            }.orEmpty(),
                    exitNodes =
                        toml
                            .getArray("exit_nodes")
                            ?.let { arr ->
                                buildList(arr.size()) {
                                    for (i in 0 until arr.size()) (arr.get(i) as? String)?.let(::add)
                                }
                            }.orEmpty(),
                    advancedSettings = flags != null,
                    enableSocks5 = socks5Proxy?.let { true },
                    socks5Port = socks5Proxy?.substringAfterLast(':')?.toIntOrNull(),
                    // 核心键为 accept_dns；兼容 GUI 层写法 enable_magic_dns；缺省与核心一致保持关闭
                    enableMagicDns =
                        flags?.getBoolean("accept_dns")
                            ?: flags?.getBoolean("enable_magic_dns") ?: false,
                    tldDnsZone = flags?.getString("tld_dns_zone"),
                    enableVpnPortal = vpnPortal != null,
                    vpnPortalListenPort =
                        vpnPortal
                            ?.getString("wireguard_listen")
                            ?.substringAfterLast(':')
                            ?.toIntOrNull() ?: 11010,
                    vpnPortalClientNetworkAddr = vpnPortalClientAddr,
                    vpnPortalClientNetworkLen = vpnPortalClientLen,
                    portForwards = portForwards,
                    acl = extractAclToml(toml), // 通过 AST 提取并安全重序列化 [acl] 表
                )
            val config =
                if (flags != null) {
                    TomlFlagDescriptors.ALL.fold(baseConfig) { acc, descriptor ->
                        descriptor.readFromToml(flags, acc)
                    }
                } else {
                    baseConfig
                }
            TomlParseOutput(
                config = config,
                warnings = warnings.toList(),
            )
        }

    /** 通过 TOML AST 提取并安全重序列化 [acl] 表（忽略字符串内伪造的 [acl] 与兄弟表）。 */
    fun extractAclToml(tomlString: String): String? {
        val parsed = Toml.parse(tomlString)
        if (parsed.hasErrors()) return null
        return extractAclToml(parsed)
    }

    internal fun extractAclToml(toml: TomlParseResult): String? {
        val aclTable = toml.get(listOf("acl")) as? TomlTable ?: return null
        return TomlGenerator.serializeTable("acl", aclTable)
    }

    private fun hasDisallowedStructuredChars(value: String): Boolean =
        value.any { ch ->
            val code = ch.code
            code <= 0x1F || code == 0x7F || ch == '"' || ch == '\'' || ch == '\\' || ch.isWhitespace()
        }

    private fun parseCidr(ipv4: String?): Pair<String?, Int> {
        if (ipv4 == null) return null to 24
        val parts = ipv4.split('/')
        if (parts.size > 2) return null to 24
        val ip = parts[0].trim()
        if (ip.isEmpty() || hasDisallowedStructuredChars(ip)) return null to 24
        val lenPart = parts.getOrNull(1)?.trim()
        if (lenPart != null && hasDisallowedStructuredChars(lenPart)) return null to 24
        return ip to (lenPart?.toIntOrNull() ?: 24)
    }

    private fun parseAddr(addr: String): Pair<String, Int> {
        val ip = addr.substringBeforeLast(':').trim()
        val port = addr.substringAfterLast(':').trim().toIntOrNull() ?: 0
        return ip to port
    }

    /** 官方公共服务器域名白名单（含子域名）。 */
    private val PUBLIC_SERVER_HOSTS = setOf("public.easytier.cn", "public.kkrainbow.top")

    /**
     * TOML 的 [[peer]] 本身没有“公共服务器/手动节点”之分，这是应用层 UI 概念，
     * 导入时只能推断。此前用「非内网地址即公服」的启发式，会把公网 IP/域名的
     * 手动 peer 误判成公共服务器并丢失 peer 列表；现仅当唯一 peer 命中官方
     * 公共服务器域名时才推断为公服模式，其余一律保留为手动节点。
     */
    private fun isPublicServerUrl(url: String): Boolean {
        if (!url.contains("://")) return false
        val host = ClashRouteGenerator.extractHost(url)?.lowercase() ?: return false
        return PUBLIC_SERVER_HOSTS.any { host == it || host.endsWith(".$it") }
    }
}
