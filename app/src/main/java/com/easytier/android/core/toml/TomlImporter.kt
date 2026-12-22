package com.easytier.android.core.toml

import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import org.tomlj.Toml

/**
 * EasyTier TOML -> NetworkConfig 解析器（导入配置用）。
 *
 * 支持完整 TOML 结构（instance_name/[network_identity]/[[peer]]/[[proxy_network]]/
 * [flags]/[[port_forward]]/[vpn_portal_config]），未知 flags 保留原值。
 */
object TomlImporter {

    fun parse(tomlString: String): Result<NetworkConfig> = runCatching {
        val toml = Toml.parse(tomlString)
        if (toml.hasErrors()) {
            throw IllegalArgumentException(
                toml.errors().joinToString("\n") { "${it.position()}: ${it.message}" },
            )
        }
        val identity = toml.getTable("network_identity")
        val peers = toml.getArray("peer")?.let { arr ->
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
        val proxyNetworks = toml.getArray("proxy_network")?.let { arr ->
            buildList(arr.size()) {
                for (i in 0 until arr.size()) {
                    val t = arr.get(i) as? org.tomlj.TomlTable ?: continue
                    val cidr = t.getString("cidr") ?: continue
                    val mapped = t.getString("mapped_cidr")
                    add(if (mapped != null) "$cidr->$mapped" else cidr)
                }
            }
        }.orEmpty()

        val portForwards = toml.getArray("port_forward")?.let { arr ->
            buildList(arr.size()) {
                for (i in 0 until arr.size()) {
                    val t = arr.get(i) as? org.tomlj.TomlTable ?: continue
                    val bind = t.getString("bind_addr") ?: continue
                    val dst = t.getString("dst_addr") ?: continue
                    val (bindIp, bindPort) = parseAddr(bind)
                    val (dstIp, dstPort) = parseAddr(dst)
                    add(
                        PortForwardEntry(
                            bindIp = bindIp,
                            bindPort = bindPort,
                            dstIp = dstIp,
                            dstPort = dstPort,
                            proto = t.getString("proto") ?: "tcp",
                        ),
                    )
                }
            }
        }.orEmpty()

        val vpnPortal = toml.getTable("vpn_portal_config")
        val socks5Proxy = toml.getString("socks5_proxy")
        val clientCidr = vpnPortal?.getString("client_cidr")

        // 推断 networking method
        val networkingMethod = when {
            peers.isEmpty() -> NetworkingMethod.Standalone
            peers.size == 1 && isPublicServerUrl(peers[0]) -> NetworkingMethod.PublicServer
            else -> NetworkingMethod.Manual
        }
        NetworkConfig(
            instanceId = null, // 导入的身份属于导出方安装，必须换新身份，避免两个客户端同 peer_id 互踢（null 保存时会生成并持久化新 UUID）
            dhcp = toml.getBoolean("dhcp") ?: true,
            virtualIpv4 = virtualIp,
            networkLength = networkLen,
            hostname = toml.getString("hostname"),
            networkName = identity?.getString("network_name")
                ?: toml.getString("instance_name") ?: "default",
            networkSecret = identity?.getString("network_secret"),
            networkingMethod = networkingMethod,
            publicServerUrl = if (networkingMethod == NetworkingMethod.PublicServer) peers.firstOrNull() else null,
            peerUrls = if (networkingMethod == NetworkingMethod.Manual) peers else emptyList(),
            proxyCidrs = proxyNetworks,
            listenerUrls = toml.getArray("listeners")?.let { arr ->
                buildList(arr.size()) {
                    for (i in 0 until arr.size()) (arr.get(i) as? String)?.let(::add)
                }
            }.orEmpty(),
            exitNodes = toml.getArray("exit_nodes")?.let { arr ->
                buildList(arr.size()) {
                    for (i in 0 until arr.size()) (arr.get(i) as? String)?.let(::add)
                }
            }.orEmpty(),
            advancedSettings = flags != null,
            latencyFirst = flags?.getBoolean("latency_first"),
            useSmoltcp = flags?.getBoolean("use_smoltcp"),
            enableKcpProxy = flags?.getBoolean("enable_kcp_proxy"),
            disableKcpInput = flags?.getBoolean("disable_kcp_input"),
            disableP2p = flags?.getBoolean("disable_p2p"),
            bindDevice = flags?.getBoolean("bind_device"),
            noTun = flags?.getBoolean("no_tun"),
            enableExitNode = flags?.getBoolean("enable_exit_node"),
            relayAllPeerRpc = flags?.getBoolean("relay_all_peer_rpc"),
            multiThread = flags?.getBoolean("multi_thread"),
            proxyForwardBySystem = flags?.getBoolean("proxy_forward_by_system"),
            disableEncryption = flags?.getBoolean("enable_encryption")?.let { !it },
            disableUdpHolePunching = flags?.getBoolean("disable_udp_hole_punching"),
            disableTcpHolePunching = flags?.getBoolean("disable_tcp_hole_punching"),
            disableSymHolePunching = flags?.getBoolean("disable_sym_hole_punching"),
            mtu = (flags?.get("mtu") as? Number)?.toInt(),
            p2pOnly = flags?.getBoolean("p2p_only"),
            lazyP2p = flags?.getBoolean("lazy_p2p"),
            needP2p = flags?.getBoolean("need_p2p"),
            disableUpnp = flags?.getBoolean("disable_upnp"),
            disableRelayData = flags?.getBoolean("disable_relay_data"),
            enableUdpBroadcastRelay = flags?.getBoolean("enable_udp_broadcast_relay"),
            disableIpv6 = flags?.getBoolean("enable_ipv6")?.let { !it },
            enableSocks5 = socks5Proxy?.let { true },
            socks5Port = socks5Proxy?.substringAfterLast(':')?.toIntOrNull(),
            dataCompressAlgo = flags?.getString("data_compress_algo"),
            encryptionAlgorithm = flags?.getString("encryption_algorithm"),
            devName = flags?.getString("dev_name"),
            instanceRecvBpsLimit = (flags?.get("instance_recv_bps_limit") as? Number)?.toLong(),
            // 核心键为 accept_dns；兼容 GUI 层写法 enable_magic_dns；缺省与核心一致保持关闭
            enableMagicDns = flags?.getBoolean("accept_dns")
                ?: flags?.getBoolean("enable_magic_dns") ?: false,
            tldDnsZone = flags?.getString("tld_dns_zone"),
            dnsForwardServers = flags?.getArray("dns_forward_servers")?.let { arr ->
                buildList(arr.size()) {
                    for (i in 0 until arr.size()) {
                        val s = arr.get(i) as? String
                        if (!s.isNullOrBlank()) add(s)
                    }
                }.takeIf { it.isNotEmpty() }
            },
            enableVpnPortal = vpnPortal != null,
            vpnPortalListenPort = vpnPortal?.getString("wireguard_listen")
                ?.substringAfterLast(':')?.toIntOrNull() ?: 11010,
            vpnPortalClientNetworkAddr = clientCidr?.substringBefore('/') ?: "10.126.126.0",
            vpnPortalClientNetworkLen = clientCidr?.substringAfterLast('/')?.toIntOrNull() ?: 24,
            portForwards = portForwards,
            acl = extractAclToml(tomlString), // 原样保留 [acl] 段，生成器会原样回写
        )
    }

    private val ACL_REGEX = Regex("(?ms)^[ \\t]*\\[acl\\].*?(?=^[ \\t]*\\[|\\z)")

    /** 提取 TOML 中的 [acl] 段原文（供重新导出保留）。容忍行首缩进，截取到下一个表头或文末。 */
    fun extractAclToml(tomlString: String): String? {
        val match = ACL_REGEX.find(tomlString.trim())
        return match?.value?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun parseCidr(ipv4: String?): Pair<String?, Int> {
        if (ipv4 == null) return null to 24
        val parts = ipv4.split('/')
        return parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: 24)
    }

    private fun parseAddr(addr: String): Pair<String, Int> {
        val ip = addr.substringBeforeLast(':')
        val port = addr.substringAfterLast(':').toIntOrNull() ?: 0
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
