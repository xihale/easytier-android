package com.easytier.android.core.toml

import com.easytier.android.data.model.NetworkConfig
import org.tomlj.TomlArray
import org.tomlj.TomlTable

/**
 * `[flags]` 单项描述符：统一维护 TOML 键名、EasyTier 核心默认值、Android 生效默认值，
 * 以及 [NetworkConfig] 与 TOML `[flags]` 之间的双向读写映射。
 */
sealed interface TomlFlagDescriptor {
    val tomlKey: String
    val coreDefault: Any?
    val androidDefault: Any?

    /** 按描述符规则向 `[flags]` 写入 TOML 值。 */
    fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    )

    /** 按描述符规则记录与核心默认值的差异（coreDefault -> effectiveValue）。 */
    fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    )

    /** 从 `[flags]` 表读取并回填到 [NetworkConfig]。 */
    fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig
}

/** 布尔型 `[flags]` 描述符（支持如 `disableEncryption <-> enable_encryption` 的反义映射）。 */
data class BooleanFlagDescriptor(
    override val tomlKey: String,
    override val coreDefault: Boolean,
    override val androidDefault: Boolean = coreDefault,
    val inverted: Boolean = false,
    val read: (NetworkConfig) -> Boolean?,
    val write: (NetworkConfig, Boolean?) -> NetworkConfig,
) : TomlFlagDescriptor {
    /** 在 [NetworkConfig] / UI 开关空间中的 Android 生效默认值。 */
    val uiDefault: Boolean
        get() = androidDefault xor inverted

    /** 判断配置值是否偏离 Android 生效默认值（用于编辑器折叠组角标计数）。 */
    fun isModifiedFromAndroidDefault(config: NetworkConfig): Boolean = (read(config) ?: uiDefault) != uiDefault

    override fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    ) {
        val raw = read(config)
        val tomlValue =
            when {
                raw != null -> if (inverted) !raw else raw
                androidDefault != coreDefault -> androidDefault
                else -> null
            }
        if (tomlValue != null) {
            flags[tomlKey] = tomlValue
        }
    }

    override fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    ) {
        val raw = read(config)
        if (androidDefault != coreDefault) {
            val effective = if (raw != null) (if (inverted) !raw else raw) else androidDefault
            if (effective != coreDefault) {
                diffs[tomlKey] = coreDefault to effective
            }
        } else if (raw != null) {
            val tomlValue = if (inverted) !raw else raw
            diffs[tomlKey] = coreDefault to tomlValue
        }
    }

    override fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig {
        val tomlValue = flags.getBoolean(tomlKey) ?: return config
        val configValue = if (inverted) !tomlValue else tomlValue
        return write(config, configValue)
    }
}

/** 32 位整型 `[flags]` 描述符（如 `mtu`）。 */
data class IntFlagDescriptor(
    override val tomlKey: String,
    override val coreDefault: Int,
    override val androidDefault: Int = coreDefault,
    val read: (NetworkConfig) -> Int?,
    val write: (NetworkConfig, Int?) -> NetworkConfig,
) : TomlFlagDescriptor {
    override fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    ) {
        read(config)?.let { flags[tomlKey] = it }
    }

    override fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    ) {
        read(config)?.let { diffs[tomlKey] = coreDefault to it }
    }

    override fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig {
        val value = (flags.get(tomlKey) as? Number)?.toInt() ?: return config
        return write(config, value)
    }
}

/** 64 位整型 `[flags]` 描述符（如 `instance_recv_bps_limit`，可选兼容旧版字符串写法）。 */
data class LongFlagDescriptor(
    override val tomlKey: String,
    override val coreDefault: Long? = null,
    override val androidDefault: Long? = coreDefault,
    val acceptLegacyString: Boolean = false,
    val read: (NetworkConfig) -> Long?,
    val write: (NetworkConfig, Long?) -> NetworkConfig,
) : TomlFlagDescriptor {
    override fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    ) {
        read(config)?.let { flags[tomlKey] = it }
    }

    override fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    ) {
        val value = read(config) ?: return
        coreDefault?.let { diffs[tomlKey] = it to value }
    }

    override fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig {
        val raw = flags.get(tomlKey) ?: return config
        val value =
            when (raw) {
                is Number -> raw.toLong()
                is String -> if (acceptLegacyString) raw.trim().toLongOrNull() else null
                else -> null
            } ?: return config
        return write(config, value)
    }
}

/** 字符串型 `[flags]` 描述符。 */
data class StringFlagDescriptor(
    override val tomlKey: String,
    override val coreDefault: String? = null,
    override val androidDefault: String? = coreDefault,
    val ignoreBlank: Boolean = false,
    val read: (NetworkConfig) -> String?,
    val write: (NetworkConfig, String?) -> NetworkConfig,
) : TomlFlagDescriptor {
    override fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    ) {
        val value = read(config)?.let { if (ignoreBlank) it.takeIf(String::isNotBlank) else it }
        if (value != null) {
            flags[tomlKey] = value
        }
    }

    override fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    ) {
        val value = read(config)?.let { if (ignoreBlank) it.takeIf(String::isNotBlank) else it } ?: return
        coreDefault?.let { diffs[tomlKey] = it to value }
    }

    override fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig {
        val value = flags.getString(tomlKey) ?: return config
        return write(config, value)
    }
}

/** 列表型 `[flags]` 的 TOML 序列化格式。 */
enum class FlagListEncoding {
    TomlArray,
    CommaSeparatedString,
}

/** 字符串列表型 `[flags]` 描述符（支持开关门控，如 `relay_network_whitelist`）。 */
data class StringListFlagDescriptor(
    override val tomlKey: String,
    override val coreDefault: Any? = null,
    override val androidDefault: Any? = coreDefault,
    val encoding: FlagListEncoding,
    val isEnabled: (NetworkConfig) -> Boolean = { true },
    val read: (NetworkConfig) -> List<String>?,
    val write: (NetworkConfig, List<String>) -> NetworkConfig,
) : TomlFlagDescriptor {
    override fun writeToToml(
        config: NetworkConfig,
        flags: MutableMap<String, Any>,
    ) {
        if (!isEnabled(config)) return
        val items = read(config)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (items.isEmpty()) return
        flags[tomlKey] =
            when (encoding) {
                FlagListEncoding.TomlArray -> items
                FlagListEncoding.CommaSeparatedString -> items.joinToString(",")
            }
    }

    override fun writeDiff(
        config: NetworkConfig,
        diffs: MutableMap<String, Pair<Any, Any>>,
    ) {
        if (!isEnabled(config)) return
        val items = read(config)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (items.isEmpty()) return
        val tomlValue: Any =
            when (encoding) {
                FlagListEncoding.TomlArray -> items
                FlagListEncoding.CommaSeparatedString -> items.joinToString(",")
            }
        coreDefault?.let { diffs[tomlKey] = it to tomlValue }
    }

    override fun readFromToml(
        flags: TomlTable,
        config: NetworkConfig,
    ): NetworkConfig {
        val raw = flags.get(tomlKey) ?: return config
        val items =
            when (raw) {
                is TomlArray -> {
                    buildList(raw.size()) {
                        for (i in 0 until raw.size()) {
                            val s = (raw.get(i) as? String)?.trim()
                            if (!s.isNullOrEmpty()) add(s)
                        }
                    }
                }

                is String -> {
                    if (encoding == FlagListEncoding.CommaSeparatedString) {
                        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    } else {
                        emptyList()
                    }
                }

                else -> {
                    emptyList()
                }
            }
        if (items.isEmpty()) return config
        return write(config, items)
    }
}

/**
 * 共享 `[flags]` 描述符注册表。
 *
 * `TomlGenerator.generate()`、`TomlGenerator.diffFromDefaults()`、`TomlImporter.parse()`、
 * 以及编辑器开关默认值/变更计数均以此表为单一事实来源。
 */
object TomlFlagDescriptors {
    val LATENCY_FIRST =
        BooleanFlagDescriptor(
            tomlKey = "latency_first",
            coreDefault = false,
            read = { it.latencyFirst },
            write = { c, v -> c.copy(latencyFirst = v) },
        )
    val PRIVATE_MODE =
        BooleanFlagDescriptor(
            tomlKey = "private_mode",
            coreDefault = false,
            read = { it.enablePrivateMode },
            write = { c, v -> c.copy(enablePrivateMode = v) },
        )
    val USE_SMOLTCP =
        BooleanFlagDescriptor(
            tomlKey = "use_smoltcp",
            coreDefault = false,
            read = { it.useSmoltcp },
            write = { c, v -> c.copy(useSmoltcp = v) },
        )
    val ENABLE_KCP_PROXY =
        BooleanFlagDescriptor(
            tomlKey = "enable_kcp_proxy",
            coreDefault = false,
            read = { it.enableKcpProxy },
            write = { c, v -> c.copy(enableKcpProxy = v) },
        )
    val DISABLE_KCP_INPUT =
        BooleanFlagDescriptor(
            tomlKey = "disable_kcp_input",
            coreDefault = false,
            read = { it.disableKcpInput },
            write = { c, v -> c.copy(disableKcpInput = v) },
        )
    val ENABLE_QUIC_PROXY =
        BooleanFlagDescriptor(
            tomlKey = "enable_quic_proxy",
            coreDefault = false,
            read = { it.enableQuicProxy },
            write = { c, v -> c.copy(enableQuicProxy = v) },
        )
    val DISABLE_QUIC_INPUT =
        BooleanFlagDescriptor(
            tomlKey = "disable_quic_input",
            coreDefault = false,
            read = { it.disableQuicInput },
            write = { c, v -> c.copy(disableQuicInput = v) },
        )
    val DISABLE_P2P =
        BooleanFlagDescriptor(
            tomlKey = "disable_p2p",
            coreDefault = false,
            read = { it.disableP2p },
            write = { c, v -> c.copy(disableP2p = v) },
        )
    val BIND_DEVICE =
        BooleanFlagDescriptor(
            tomlKey = "bind_device",
            coreDefault = true,
            read = { it.bindDevice },
            write = { c, v -> c.copy(bindDevice = v) },
        )
    val NO_TUN =
        BooleanFlagDescriptor(
            tomlKey = "no_tun",
            coreDefault = false,
            read = { it.noTun },
            write = { c, v -> c.copy(noTun = v) },
        )
    val ENABLE_EXIT_NODE =
        BooleanFlagDescriptor(
            tomlKey = "enable_exit_node",
            coreDefault = false,
            read = { it.enableExitNode },
            write = { c, v -> c.copy(enableExitNode = v) },
        )
    val RELAY_ALL_PEER_RPC =
        BooleanFlagDescriptor(
            tomlKey = "relay_all_peer_rpc",
            coreDefault = false,
            read = { it.relayAllPeerRpc },
            write = { c, v -> c.copy(relayAllPeerRpc = v) },
        )
    val MULTI_THREAD =
        BooleanFlagDescriptor(
            tomlKey = "multi_thread",
            coreDefault = true,
            read = { it.multiThread },
            write = { c, v -> c.copy(multiThread = v) },
        )
    val PROXY_FORWARD_BY_SYSTEM =
        BooleanFlagDescriptor(
            tomlKey = "proxy_forward_by_system",
            coreDefault = false,
            read = { it.proxyForwardBySystem },
            write = { c, v -> c.copy(proxyForwardBySystem = v) },
        )
    val ENABLE_ENCRYPTION =
        BooleanFlagDescriptor(
            tomlKey = "enable_encryption",
            coreDefault = true,
            inverted = true,
            read = { it.disableEncryption },
            write = { c, v -> c.copy(disableEncryption = v) },
        )
    val DISABLE_UDP_HOLE_PUNCHING =
        BooleanFlagDescriptor(
            tomlKey = "disable_udp_hole_punching",
            coreDefault = false,
            read = { it.disableUdpHolePunching },
            write = { c, v -> c.copy(disableUdpHolePunching = v) },
        )
    val DISABLE_TCP_HOLE_PUNCHING =
        BooleanFlagDescriptor(
            tomlKey = "disable_tcp_hole_punching",
            coreDefault = false,
            read = { it.disableTcpHolePunching },
            write = { c, v -> c.copy(disableTcpHolePunching = v) },
        )
    val DISABLE_SYM_HOLE_PUNCHING =
        BooleanFlagDescriptor(
            tomlKey = "disable_sym_hole_punching",
            coreDefault = false,
            read = { it.disableSymHolePunching },
            write = { c, v -> c.copy(disableSymHolePunching = v) },
        )
    val MTU =
        IntFlagDescriptor(
            tomlKey = "mtu",
            coreDefault = 1380,
            read = { it.mtu },
            write = { c, v -> c.copy(mtu = v) },
        )
    val P2P_ONLY =
        BooleanFlagDescriptor(
            tomlKey = "p2p_only",
            coreDefault = false,
            read = { it.p2pOnly },
            write = { c, v -> c.copy(p2pOnly = v) },
        )

    // Android 端默认开启 lazy_p2p（核心默认为 false）：仅在有业务流量时才触发 P2P 打洞，
    // 避免多节点或内网不可达节点在蜂窝网络下持续高频探测耗电；显式设为 false 时仍尊重用户配置。
    val LAZY_P2P =
        BooleanFlagDescriptor(
            tomlKey = "lazy_p2p",
            coreDefault = false,
            androidDefault = true,
            read = { it.lazyP2p },
            write = { c, v -> c.copy(lazyP2p = v) },
        )
    val NEED_P2P =
        BooleanFlagDescriptor(
            tomlKey = "need_p2p",
            coreDefault = false,
            read = { it.needP2p },
            write = { c, v -> c.copy(needP2p = v) },
        )

    // Android 端默认关闭 UPnP（核心默认为 false）：蜂窝与常见 Wi-Fi 环境下 SSDP 组播探测基本无效，
    // 还会周期性唤醒无线芯片并增加内核态 UDP 开销；显式设为 false 时仍尊重用户配置。
    val DISABLE_UPNP =
        BooleanFlagDescriptor(
            tomlKey = "disable_upnp",
            coreDefault = false,
            androidDefault = true,
            read = { it.disableUpnp },
            write = { c, v -> c.copy(disableUpnp = v) },
        )
    val DISABLE_RELAY_DATA =
        BooleanFlagDescriptor(
            tomlKey = "disable_relay_data",
            coreDefault = false,
            read = { it.disableRelayData },
            write = { c, v -> c.copy(disableRelayData = v) },
        )
    val ENABLE_UDP_BROADCAST_RELAY =
        BooleanFlagDescriptor(
            tomlKey = "enable_udp_broadcast_relay",
            coreDefault = false,
            read = { it.enableUdpBroadcastRelay },
            write = { c, v -> c.copy(enableUdpBroadcastRelay = v) },
        )
    val ENABLE_IPV6 =
        BooleanFlagDescriptor(
            tomlKey = "enable_ipv6",
            coreDefault = true,
            inverted = true,
            read = { it.disableIpv6 },
            write = { c, v -> c.copy(disableIpv6 = v) },
        )
    val DATA_COMPRESS_ALGO =
        StringFlagDescriptor(
            tomlKey = "data_compress_algo",
            read = { it.dataCompressAlgo },
            write = { c, v -> c.copy(dataCompressAlgo = v) },
        )
    val ENCRYPTION_ALGORITHM =
        StringFlagDescriptor(
            tomlKey = "encryption_algorithm",
            read = { it.encryptionAlgorithm },
            write = { c, v -> c.copy(encryptionAlgorithm = v) },
        )
    val DEV_NAME =
        StringFlagDescriptor(
            tomlKey = "dev_name",
            ignoreBlank = true,
            read = { it.devName },
            write = { c, v -> c.copy(devName = v) },
        )
    val INSTANCE_RECV_BPS_LIMIT =
        LongFlagDescriptor(
            tomlKey = "instance_recv_bps_limit",
            coreDefault = 0L,
            acceptLegacyString = true,
            read = { it.instanceRecvBpsLimit },
            write = { c, v -> c.copy(instanceRecvBpsLimit = v) },
        )
    val RELAY_NETWORK_WHITELIST =
        StringListFlagDescriptor(
            tomlKey = "relay_network_whitelist",
            coreDefault = "*",
            encoding = FlagListEncoding.CommaSeparatedString,
            isEnabled = { it.enableRelayNetworkWhitelist == true },
            read = { it.relayNetworkWhitelist },
            write = { c, items ->
                c.copy(
                    enableRelayNetworkWhitelist = true,
                    relayNetworkWhitelist = items,
                )
            },
        )
    val DNS_FORWARD_SERVERS =
        StringListFlagDescriptor(
            tomlKey = "dns_forward_servers",
            encoding = FlagListEncoding.TomlArray,
            read = { it.dnsForwardServers },
            write = { c, items -> c.copy(dnsForwardServers = items) },
        )

    /** 全量 `[flags]` 描述符（按 TOML 输出顺序排列）。 */
    val ALL: List<TomlFlagDescriptor> =
        listOf(
            LATENCY_FIRST,
            PRIVATE_MODE,
            USE_SMOLTCP,
            ENABLE_KCP_PROXY,
            DISABLE_KCP_INPUT,
            ENABLE_QUIC_PROXY,
            DISABLE_QUIC_INPUT,
            DISABLE_P2P,
            BIND_DEVICE,
            NO_TUN,
            ENABLE_EXIT_NODE,
            RELAY_ALL_PEER_RPC,
            MULTI_THREAD,
            PROXY_FORWARD_BY_SYSTEM,
            ENABLE_ENCRYPTION,
            DISABLE_UDP_HOLE_PUNCHING,
            DISABLE_TCP_HOLE_PUNCHING,
            DISABLE_SYM_HOLE_PUNCHING,
            MTU,
            P2P_ONLY,
            LAZY_P2P,
            NEED_P2P,
            DISABLE_UPNP,
            DISABLE_RELAY_DATA,
            ENABLE_UDP_BROADCAST_RELAY,
            ENABLE_IPV6,
            DATA_COMPRESS_ALGO,
            ENCRYPTION_ALGORITHM,
            DEV_NAME,
            INSTANCE_RECV_BPS_LIMIT,
            RELAY_NETWORK_WHITELIST,
            DNS_FORWARD_SERVERS,
        )

    /** 编辑器「P2P 与打洞」折叠分组开关。 */
    val P2P_FLAGS: List<BooleanFlagDescriptor> =
        listOf(
            DISABLE_P2P,
            P2P_ONLY,
            LAZY_P2P,
            NEED_P2P,
            DISABLE_UDP_HOLE_PUNCHING,
            DISABLE_TCP_HOLE_PUNCHING,
            DISABLE_SYM_HOLE_PUNCHING,
            DISABLE_UPNP,
            DISABLE_RELAY_DATA,
            RELAY_ALL_PEER_RPC,
        )

    /** 编辑器「传输协议与代理」折叠分组开关。 */
    val TRANSPORT_FLAGS: List<BooleanFlagDescriptor> =
        listOf(
            ENABLE_KCP_PROXY,
            DISABLE_KCP_INPUT,
            ENABLE_QUIC_PROXY,
            DISABLE_QUIC_INPUT,
            USE_SMOLTCP,
            ENABLE_UDP_BROADCAST_RELAY,
        )

    /** 编辑器「安全与底层」折叠分组开关。 */
    val SECURITY_FLAGS: List<BooleanFlagDescriptor> =
        listOf(
            ENABLE_ENCRYPTION,
            BIND_DEVICE,
            PROXY_FORWARD_BY_SYSTEM,
        )
}
