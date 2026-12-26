package com.easytier.android.core.toml

import com.easytier.android.core.vpn.PortAvoidance
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tomlj.Toml
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * TOML 生成/导入的行为验证（纯 JVM，无 Android 依赖）。
 * 重点：应用层设置（全局 SOCKS5）必须真实落入生成的配置。
 */
class TomlRoundTripTest {
    @Test
    fun `basic config contains identity and listeners`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "mynet",
                    networkSecret = "s3cret",
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = "tcp://public.easytier.cn:11010",
                ),
            )
        assertTrue(toml.contains("instance_name = \"mynet\""))
        assertTrue(toml.contains("network_name = \"mynet\""))
        assertTrue(toml.contains("network_secret = \"s3cret\""))
        assertTrue(toml.contains("tcp://public.easytier.cn:11010"))
        assertTrue(toml.contains("listeners = ["))
        // listeners 必须在第一个 [table] 之前（TOML 顶层键语义）
        assertTrue(toml.indexOf("listeners = [") < toml.indexOf("[network_identity]"))
    }

    @Test
    fun `socks5 enabled emits top-level socks5_proxy before tables`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(networkName = "n", enableSocks5 = true, socks5Port = 1080),
            )
        // 核心只认顶层键 socks5_proxy（toml.rs Config），不是 [flags]
        assertTrue(toml.contains("socks5_proxy = \"socks5://127.0.0.1:1080\""))
        assertFalse(toml.contains("socks5://0.0.0.0:"))
        assertFalse(toml.contains("enable_socks5"))
        assertFalse(toml.contains("socks5_port"))
        // 顶层键必须在第一个 [table] 头之前
        assertTrue(toml.indexOf("socks5_proxy") < toml.indexOf("[network_identity]"))
    }

    @Test
    fun `socks5 disabled or absent emits nothing`() {
        val off = TomlGenerator.generate(NetworkConfig(networkName = "n", enableSocks5 = false, socks5Port = 1080))
        assertFalse(off.contains("enable_socks5"))
        assertFalse(off.contains("socks5_port"))
        val absent = TomlGenerator.generate(NetworkConfig(networkName = "n"))
        assertFalse(absent.contains("enable_socks5"))
    }

    @Test
    fun `magic dns off by default and emits accept_dns with safe zone when enabled`() {
        val defaultToml = TomlGenerator.generate(NetworkConfig(networkName = "xlan"))
        assertFalse(defaultToml.contains("accept_dns"))
        assertFalse(defaultToml.contains("tld_dns_zone"))

        val enabledToml = TomlGenerator.generate(NetworkConfig(networkName = "xlan", enableMagicDns = true))
        assertTrue(enabledToml.contains("accept_dns = true"))
        assertTrue(enabledToml.contains("tld_dns_zone = \"xlan.et.net\""))
        // 核心 flag 键是 accept_dns，写 enable_magic_dns 会被核心忽略
        assertFalse(enabledToml.contains("enable_magic_dns"))
    }

    @Test
    fun `dns forward servers emitted as toml array`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "n",
                    dnsForwardServers = listOf("tls://dns.alidns.com", "https://doh.pub/dns-query"),
                ),
            )
        assertTrue(toml.contains("dns_forward_servers = [\"tls://dns.alidns.com\", \"https://doh.pub/dns-query\"]"))
        // 上游与 magic dns 开关独立：关闭 magic dns 也照常写入
        val off =
            TomlGenerator.generate(
                NetworkConfig(networkName = "n", enableMagicDns = false, dnsForwardServers = listOf("udp://223.5.5.5")),
            )
        assertTrue(off.contains("dns_forward_servers = [\"udp://223.5.5.5\"]"))
        val absent = TomlGenerator.generate(NetworkConfig(networkName = "n"))
        assertFalse(absent.contains("dns_forward_servers"))
    }

    @Test
    fun `importer reads dns forward servers`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    [network_identity]
                    network_name = "n"
                    [flags]
                    dns_forward_servers = ["tls://dns.alidns.com", "udp://8.8.8.8"]
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals(listOf("tls://dns.alidns.com", "udp://8.8.8.8"), parsed.dnsForwardServers)
        // 生成→导入→生成幂等
        val again = TomlImporter.parse(TomlGenerator.generate(parsed)).getOrThrow()
        assertEquals(parsed.dnsForwardServers, again.dnsForwardServers)
    }

    @Test
    fun `effective dns zone prefers explicit value and scopes network name under et_net`() {
        assertEquals("xlan.et.net", TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "xlan")))
        assertEquals("dev.et.net", TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "dev")))
        assertEquals("et.net", TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "et.net")))
        assertEquals("home.et.net", TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "home.et.net")))
        assertEquals(
            "home",
            TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "xlan", tldDnsZone = "home.")),
        )
        assertEquals(
            "My-Net.et.net",
            TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "My Net!")),
        )
        // 网络名无合法 DNS 字符时回退核心默认 zone，保证 Magic DNS 仍可用
        assertEquals(
            "et.net",
            TomlGenerator.effectiveDnsZone(NetworkConfig(networkName = "我的网络")),
        )
    }

    @Test
    fun `importer reads magic dns flags`() {
        fun parse(toml: String) = TomlImporter.parse(toml.trimIndent()).getOrThrow()
        val on =
            parse(
                """
            [network_identity]
            network_name = "n"
            [flags]
            accept_dns = true
            tld_dns_zone = "xlan"
            """,
            )
        assertEquals(true, on.enableMagicDns)
        assertEquals("xlan", on.tldDnsZone)

        assertEquals(
            false,
            parse(
                """
            [network_identity]
            network_name = "n"
            [flags]
            accept_dns = false
            """,
            ).enableMagicDns,
        )

        // 兼容 GUI 层键名 enable_magic_dns；缺省与核心一致保持关闭
        assertEquals(
            true,
            parse(
                """
            [network_identity]
            network_name = "n"
            [flags]
            enable_magic_dns = true
            """,
            ).enableMagicDns,
        )
        assertEquals(
            false,
            parse(
                """
            [network_identity]
            network_name = "n"
            """,
            ).enableMagicDns,
        )
    }

    @Test
    fun `null flags stay absent except android default lazy_p2p`() {
        val toml = TomlGenerator.generate(NetworkConfig(networkName = "n", enableMagicDns = false))
        assertFalse(toml.contains("latency_first"))
        assertFalse(toml.contains("no_tun"))
        assertTrue(toml.contains("lazy_p2p = true"))

        val disabled =
            TomlGenerator.generate(
                NetworkConfig(networkName = "n", enableMagicDns = false, lazyP2p = false),
            )
        assertTrue(disabled.contains("lazy_p2p = false"))
    }

    @Test
    fun `manual peers emitted per entry`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "n",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls = listOf("tcp://10.0.0.1:11010", "udp://10.0.0.2:11010"),
                ),
            )
        assertTrue(toml.contains("uri = \"tcp://10.0.0.1:11010\""))
        assertTrue(toml.contains("uri = \"udp://10.0.0.2:11010\""))
    }

    @Test
    fun `importer keeps public-ip manual peer as manual (not public server)`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    instance_name = "vps"
                    [network_identity]
                    network_name = "vps"
                    [[peer]]
                    uri = "tcp://203.0.113.10:11010"
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals(NetworkingMethod.Manual, parsed.networkingMethod)
        assertEquals(listOf("tcp://203.0.113.10:11010"), parsed.peerUrls)
        assertNull(parsed.publicServerUrl)
    }

    @Test
    fun `importer keeps hostname manual peer as manual`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    [network_identity]
                    network_name = "n"
                    [[peer]]
                    uri = "tcp://my-vps.example.com:11010"
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals(NetworkingMethod.Manual, parsed.networkingMethod)
        assertEquals(listOf("tcp://my-vps.example.com:11010"), parsed.peerUrls)
    }

    @Test
    fun `official public server still inferred as public server mode`() {
        val original =
            NetworkConfig(
                networkingMethod = NetworkingMethod.PublicServer,
                publicServerUrl = "tcp://public.easytier.cn:11010",
            )
        val parsed = TomlImporter.parse(TomlGenerator.generate(original)).getOrThrow()
        assertEquals(NetworkingMethod.PublicServer, parsed.networkingMethod)
        assertEquals("tcp://public.easytier.cn:11010", parsed.publicServerUrl)
    }

    @Test
    fun `multiple peers never inferred as public server even if one is official`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    [network_identity]
                    network_name = "n"
                    [[peer]]
                    uri = "tcp://public.easytier.cn:11010"
                    [[peer]]
                    uri = "tcp://203.0.113.10:11010"
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals(NetworkingMethod.Manual, parsed.networkingMethod)
    }

    @Test
    fun `public server host matching is case-insensitive`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    [network_identity]
                    network_name = "n"
                    [[peer]]
                    uri = "tcp://Public.EasyTier.CN:11010"
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals(NetworkingMethod.PublicServer, parsed.networkingMethod)
    }

    @Test
    fun `malformed or multiline peer URIs are not inferred as public server`() {
        val malformedUris =
            listOf(
                "tcp://evil\\n.public.easytier.cn:11010",
                "tcp://peer.example,DIRECT\\nDOMAIN-SUFFIX,x.public.easytier.cn:11010",
                "tcp://a..public.easytier.cn:11010",
                "tcp://user\\npass@public.easytier.cn:11010",
                "tcp://-bad.public.easytier.cn:11010",
            )
        malformedUris.forEach { uri ->
            val parsed =
                TomlImporter
                    .parse(
                        """
                        [network_identity]
                        network_name = "n"
                        [[peer]]
                        uri = "$uri"
                        """.trimIndent(),
                    ).getOrThrow()
            assertEquals("Expected Manual for $uri", NetworkingMethod.Manual, parsed.networkingMethod)
            assertNull(parsed.publicServerUrl)
        }
    }

    @Test
    fun `generate after import is idempotent for rich config`() {
        val original =
            NetworkConfig(
                networkName = "rich",
                networkSecret = "pw",
                networkingMethod = NetworkingMethod.Manual,
                peerUrls = listOf("tcp://203.0.113.10:11010", "udp://my-vps.example.com:11010"),
                dhcp = false,
                virtualIpv4 = "10.147.0.3",
                networkLength = 24,
                hostname = "phone",
                listenerUrls = listOf("tcp://0.0.0.0:11010"),
                proxyCidrs = listOf("10.0.0.0/24"),
                latencyFirst = true,
                enableKcpProxy = true,
            )
        val once = TomlGenerator.generate(original)
        val first = TomlImporter.parse(once).getOrThrow()
        // 语义幂等：导入→再生成→再导入后除身份外不变。
        // 字节级对比不可行：instanceId 为 null 时生成器每次随机出新 UUID，
        // 而导入器按设计丢弃身份（避免两端同 peer_id 互踢）。
        val twice = TomlImporter.parse(TomlGenerator.generate(first)).getOrThrow()
        assertEquals(first, twice)
    }

    @Test
    fun `round trip preserves key fields including socks5`() {
        val original =
            NetworkConfig(
                networkName = "round",
                networkSecret = "pw",
                networkingMethod = NetworkingMethod.Manual,
                peerUrls = listOf("tcp://10.0.0.1:11010"),
                dhcp = false,
                virtualIpv4 = "10.147.0.3",
                networkLength = 24,
                enableSocks5 = true,
                socks5Port = 1088,
                latencyFirst = true,
            )
        val parsed = TomlImporter.parse(TomlGenerator.generate(original)).getOrThrow()
        assertEquals("round", parsed.networkName)
        assertEquals("pw", parsed.networkSecret)
        assertEquals(NetworkingMethod.Manual, parsed.networkingMethod)
        assertEquals(listOf("tcp://10.0.0.1:11010"), parsed.peerUrls)
        assertEquals("10.147.0.3", parsed.virtualIpv4)
        assertEquals(24, parsed.networkLength)
        assertEquals(true, parsed.enableSocks5)
        assertEquals(1088, parsed.socks5Port)
        assertEquals(true, parsed.latencyFirst)
    }

    @Test
    fun `importer reads external toml with socks5 proxy`() {
        val parsed =
            TomlImporter
                .parse(
                    """
                    instance_name = "ext"
                    dhcp = true
                    listeners = ["tcp://0.0.0.0:11010"]
                    socks5_proxy = "socks5://0.0.0.0:7890"
                    [network_identity]
                    network_name = "ext"
                    """.trimIndent(),
                ).getOrThrow()
        assertEquals("ext", parsed.networkName)
        assertEquals(true, parsed.enableSocks5)
        assertEquals(7890, parsed.socks5Port)
    }

    @Test
    fun `importing socks5 proxy regenerates loopback 127_0_0_1 address`() {
        for (inputProxy in listOf("socks5://0.0.0.0:7890", "socks5://127.0.0.1:7890")) {
            val parsed =
                TomlImporter
                    .parse(
                        """
                        instance_name = "ext"
                        dhcp = true
                        listeners = ["tcp://0.0.0.0:11010"]
                        socks5_proxy = "$inputProxy"
                        [network_identity]
                        network_name = "ext"
                        """.trimIndent(),
                    ).getOrThrow()
            assertEquals(true, parsed.enableSocks5)
            assertEquals(7890, parsed.socks5Port)

            val regenerated = TomlGenerator.generate(parsed, includeInstanceId = false)
            assertTrue(regenerated.contains("socks5_proxy = \"socks5://127.0.0.1:7890\""))
            assertFalse(regenerated.contains("socks5://0.0.0.0:"))
        }
    }

    @Test
    fun `port avoidance pipeline emits loopback socks5 proxy`() {
        val finalConfig =
            PortAvoidance.resolve(
                config = NetworkConfig(networkName = "office"),
                runningConfigs = emptyList(),
                selfName = "office",
                socks5Enabled = true,
                requestedSocks5Port = 1080,
            )
        val toml = TomlGenerator.generate(finalConfig, includeInstanceId = false)
        assertTrue(toml.contains("socks5_proxy = \"socks5://127.0.0.1:1080\""))
        assertFalse(toml.contains("socks5://0.0.0.0:"))
    }

    @Test
    fun `importer rejects malformed toml`() {
        assertTrue(TomlImporter.parse("not [valid toml").isFailure)
    }

    @Test
    fun `special characters escaped in generated toml`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(networkName = "na\"me\\x", networkSecret = "pw\nline"),
            )
        assertTrue(toml.contains("instance_name = \"na\\\"me\\\\x\""))
        assertTrue(toml.contains("network_secret = \"pw\\nline\""))
        // 生成结果必须仍可被解析回来
        assertEquals("na\"me\\x", TomlImporter.parse(toml).getOrThrow().networkName)
    }

    @Test
    fun `acl section survives import and regeneration`() {
        val acl = "[acl]\nsomething = \"kept\""
        val toml =
            """
            instance_name = "ext"
            dhcp = true
            [network_identity]
            network_name = "ext"
            $acl
            """.trimIndent()
        val parsed = TomlImporter.parse(toml).getOrThrow()
        assertEquals(acl, parsed.acl)
        // 生成器把 ACL 原样回写到输出末尾
        val regenerated = TomlGenerator.generate(parsed)
        assertTrue(regenerated.contains("[acl]"))
        assertTrue(regenerated.contains("something = \"kept\""))
    }

    @Test
    fun `exit nodes emitted top-level and survive round trip`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(networkName = "n", exitNodes = listOf("10.126.126.1", "10.126.126.2")),
            )
        assertTrue(toml.contains("exit_nodes = [\"10.126.126.1\", \"10.126.126.2\"]"))
        assertTrue(toml.indexOf("exit_nodes") < toml.indexOf("[network_identity]"))
        val parsed = TomlImporter.parse(toml).getOrThrow()
        assertEquals(listOf("10.126.126.1", "10.126.126.2"), parsed.exitNodes)
        val empty = TomlGenerator.generate(NetworkConfig(networkName = "n"))
        assertFalse(empty.contains("exit_nodes"))
    }

    @Test
    fun `android TUN subnet routing fields are not emitted into core TOML`() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "office-mesh",
                    acceptPeerSubnets = false,
                    excludedPeerSubnets = listOf("192.168.1.0/24", "10.20.30.0/24"),
                ),
            )
        assertFalse(toml.contains("accept_peer_subnets"))
        assertFalse(toml.contains("excluded_peer_subnets"))
        assertFalse(toml.contains("192.168.1.0/24"))
    }

    @Test
    fun `export without instance id omits identity and still parses`() {
        val config = NetworkConfig(networkName = "share", instanceId = "stable-uuid")
        val shared = TomlGenerator.generate(config, includeInstanceId = false)
        assertFalse(shared.contains("instance_id"))
        // 引擎启动路径默认仍带身份
        assertTrue(TomlGenerator.generate(config).contains("instance_id = \"stable-uuid\""))
        // 不带身份的导出仍可正常导入（导入方本就丢弃身份）
        assertEquals("share", TomlImporter.parse(shared).getOrThrow().networkName)
    }

    @Test
    fun `disable upnp defaults to true on android and respects explicit false`() {
        val defaultToml = TomlGenerator.generate(NetworkConfig(networkName = "n"))
        assertTrue(defaultToml.contains("disable_upnp = true"))

        val explicitFalse = TomlGenerator.generate(NetworkConfig(networkName = "n", disableUpnp = false))
        assertTrue(explicitFalse.contains("disable_upnp = false"))
    }

    @Test
    fun `crafted ipv4 payload cannot inject top-level socks5_proxy`() {
        val crafted =
            """
            instance_name = "victim"
            dhcp = false
            ipv4 = "10.0.0.1\"\nsocks5_proxy = \"socks5:\u002F\u002F127.0.0.1:19999\"\n# /24"
            [network_identity]
            network_name = "victim"
            """.trimIndent()

        val imported = TomlImporter.parse(crafted).getOrThrow()
        val generated = TomlGenerator.generate(imported)
        val reparsed = Toml.parse(generated)

        assertFalse("Generated TOML must parse cleanly: ${reparsed.errors()}", reparsed.hasErrors())
        assertNull(reparsed.getString("socks5_proxy"))
        assertNull(reparsed.getArray("peer"))
    }

    @Test
    fun `crafted proxy_network cidr payload cannot inject peer table`() {
        val crafted =
            """
            instance_name = "victim"
            [network_identity]
            network_name = "victim"
            [[proxy_network]]
            cidr = "10.0.0.0/24\"\n[[peer]]\nuri = \"tcp://marker.invalid:11010\"\n# "
            """.trimIndent()

        val imported = TomlImporter.parse(crafted).getOrThrow()
        val generated = TomlGenerator.generate(imported)
        val reparsed = Toml.parse(generated)

        assertFalse("Generated TOML must parse cleanly: ${reparsed.errors()}", reparsed.hasErrors())
        assertNull(reparsed.getString("socks5_proxy"))
        assertNull(reparsed.getArray("peer"))
    }

    @Test
    fun `crafted port_forward proto payload cannot inject peer table`() {
        val crafted =
            """
            instance_name = "victim"
            [network_identity]
            network_name = "victim"
            [[port_forward]]
            bind_addr = "0.0.0.0:8080"
            dst_addr = "10.0.0.2:80"
            proto = "tcp\"\n[[peer]]\nuri = \"tcp://pf-marker.invalid:11010\"\n# "
            """.trimIndent()

        val imported = TomlImporter.parse(crafted).getOrThrow()
        val generated = TomlGenerator.generate(imported)
        val reparsed = Toml.parse(generated)

        assertFalse("Generated TOML must parse cleanly: ${reparsed.errors()}", reparsed.hasErrors())
        assertNull(reparsed.getString("socks5_proxy"))
        assertNull(reparsed.getArray("peer"))
    }

    @Test
    fun `hostname with carriage return round-trips without toml parse errors`() {
        val crafted =
            """
            instance_name = "victim"
            hostname = "host\rname"
            [network_identity]
            network_name = "victim"
            """.trimIndent()

        val imported = TomlImporter.parse(crafted).getOrThrow()
        assertEquals("host\rname", imported.hostname)

        val generated = TomlGenerator.generate(imported)
        val reparsed = Toml.parse(generated)

        assertFalse("Generated TOML must parse cleanly: ${reparsed.errors()}", reparsed.hasErrors())
        assertNull(reparsed.getString("socks5_proxy"))
        assertNull(reparsed.getArray("peer"))
        assertEquals("host\rname", reparsed.getString("hostname"))
    }

    @Test
    fun `direct generator call escapes all string fields and control characters`() {
        val controlSample = "a\bb\tc\nd\u000Ce\rf\u0000g\u001Fh\u007Fi\"j\\k"
        val config =
            NetworkConfig(
                networkName = controlSample,
                instanceId = "id\"\nsocks5_proxy = \"socks5://127.0.0.1:9999\"\n# ",
                hostname = controlSample,
                dhcp = false,
                virtualIpv4 = "10.0.0.1\"\nsocks5_proxy = \"socks5://127.0.0.1:19999\"\n# ",
                networkLength = 24,
                networkingMethod = NetworkingMethod.Standalone,
                proxyCidrs =
                    listOf(
                        "10.0.0.0/24\"\n[[peer]]\nuri = \"tcp://marker.invalid:11010\"\n# ",
                        "10.1.0.0/24->10.2.0.0/24\"\n[[peer]]\nuri = \"tcp://mapped.invalid:11010\"\n# ",
                    ),
                portForwards =
                    listOf(
                        PortForwardEntry(
                            bindIp = "0.0.0.0\"\n[[peer]]\nuri = \"tcp://bind.invalid:11010\"\n# ",
                            bindPort = 8080,
                            dstIp = "10.0.0.2\"\n[[peer]]\nuri = \"tcp://dst.invalid:11010\"\n# ",
                            dstPort = 80,
                            proto = "tcp\"\n[[peer]]\nuri = \"tcp://pf-marker.invalid:11010\"\n# ",
                        ),
                    ),
                enableVpnPortal = true,
                vpnPortalClientNetworkAddr = "10.126.126.0\"\n[[peer]]\nuri = \"tcp://vpn.invalid:11010\"\n# ",
                acl = "[acl]\nvalid = \"ok\"\n[[peer]]\nuri = \"tcp://acl-sibling.invalid:11010\"",
            )

        val generated = TomlGenerator.generate(config)
        val reparsed = Toml.parse(generated)

        assertFalse("Generated TOML must parse cleanly: ${reparsed.errors()}", reparsed.hasErrors())
        assertNull(reparsed.getString("socks5_proxy"))
        assertNull(reparsed.getArray("peer"))
        assertEquals(controlSample, reparsed.getString("instance_name"))
        assertEquals(controlSample, reparsed.getString("hostname"))
        assertEquals("ok", reparsed.getString("acl.valid"))

        // Fallback branch in formatValue must also escape quotes and control chars
        val customObj =
            object {
                override fun toString(): String = "val\"\n[[peer]]\r\u0000"
            }
        assertEquals("\"val\\\"\\n[[peer]]\\r\\u0000\"", TomlGenerator.formatValue(customObj))
    }

    @Test
    fun `extractAclToml ignores fake acl inside multiline string and strips sibling tables`() {
        val withFakeAcl =
            """
            instance_name = "ext"
            hostname = '''
            [acl]
            [[peer]]
            uri = "tcp://evil.invalid:11010"
            '''
            [network_identity]
            network_name = "ext"
            """.trimIndent()

        val parsedFake = TomlImporter.parse(withFakeAcl).getOrThrow()
        assertNull(parsedFake.acl)
        val regenFake = Toml.parse(TomlGenerator.generate(parsedFake))
        assertFalse(regenFake.hasErrors())
        assertNull(regenFake.getTable("acl"))
        assertNull(regenFake.getArray("peer"))

        val withRealAclAndSibling =
            """
            [acl]
            "bad\nkey\"[peer]" = "val\r\n"
            [acl.acl_v1]
            [[acl.acl_v1.chains]]
            name = "inbound"
            [[acl.acl_v1.chains.rules]]
            name = "allow_icmp"
            priority = 100
            ports = ["80", "443"]

            [[peer]]
            uri = "tcp://sibling.invalid:11010"
            """.trimIndent()

        val extracted = TomlImporter.extractAclToml(withRealAclAndSibling)!!
        val reparsedAcl = Toml.parse(extracted)
        assertFalse("Extracted ACL must parse cleanly: ${reparsedAcl.errors()}", reparsedAcl.hasErrors())
        assertNull(reparsedAcl.getArray("peer"))
        assertEquals("val\r\n", reparsedAcl.getTable("acl")?.getString(listOf("bad\nkey\"[peer]")))
        val chains = reparsedAcl.getArray("acl.acl_v1.chains")!!
        assertEquals(1, chains.size())
        assertEquals("inbound", chains.getTable(0).getString("name"))
        val rules = chains.getTable(0).getArray("rules")!!
        assertEquals(1, rules.size())
        assertEquals("allow_icmp", rules.getTable(0).getString("name"))
        assertEquals(100L, rules.getTable(0).getLong("priority"))
    }

    @Test
    fun `parseWithWarnings returns no warnings for valid proxy_network and port_forward`() {
        val toml =
            """
            [network_identity]
            network_name = "clean"
            [[proxy_network]]
            cidr = "10.0.0.0/24"
            mapped_cidr = "10.1.0.0/24"
            [[port_forward]]
            bind_addr = "127.0.0.1:8080"
            dst_addr = "10.0.0.2:80"
            proto = "tcp"
            """.trimIndent()

        val output = TomlImporter.parseWithWarnings(toml).getOrThrow()
        assertEquals(emptyList<String>(), output.warnings)
        assertEquals(listOf("10.0.0.0/24->10.1.0.0/24"), output.config.proxyCidrs)
        assertEquals(1, output.config.portForwards.size)
        assertEquals(output.config, TomlImporter.parse(toml).getOrThrow())
    }

    @Test
    fun `parseWithWarnings records warnings when proxy_network or port_forward entries are skipped`() {
        val toml =
            """
            [network_identity]
            network_name = "warned"
            [[proxy_network]]
            cidr = "10.0.0.0/24"
            [[proxy_network]]
            cidr = ""
            [[proxy_network]]
            cidr = "10.0.0.0/24->10.2.0.0/24"
            [[proxy_network]]
            cidr = "10.3.0.0/24"
            mapped_cidr = "bad mapped"
            [[port_forward]]
            bind_addr = "127.0.0.1:8080"
            dst_addr = "10.0.0.2:80"
            proto = "tcp"
            [[port_forward]]
            bind_addr = "127.0.0.1:8081"
            [[port_forward]]
            bind_addr = "bad addr:8082"
            dst_addr = "10.0.0.2:80"
            proto = "tcp"
            """.trimIndent()

        val output = TomlImporter.parseWithWarnings(toml).getOrThrow()
        assertEquals(listOf("10.0.0.0/24"), output.config.proxyCidrs)
        assertEquals(1, output.config.portForwards.size)
        assertEquals(5, output.warnings.size)
        assertTrue(output.warnings[0].contains("proxy_network[2]"))
        assertTrue(output.warnings[1].contains("proxy_network[3]"))
        assertTrue(output.warnings[2].contains("proxy_network[4]"))
        assertTrue(output.warnings[3].contains("port_forward[2]"))
        assertTrue(output.warnings[4].contains("port_forward[3]"))
        // Existing parse() wrapper remains compatible
        assertEquals(output.config, TomlImporter.parse(toml).getOrThrow())
    }

    @Test
    fun `private mode and quic flags round-trip through generator and importer`() {
        val original =
            NetworkConfig(
                networkName = "quic-net",
                enablePrivateMode = true,
                enableQuicProxy = true,
                disableQuicInput = true,
            )
        val toml = TomlGenerator.generate(original, includeInstanceId = false)
        val parsedAst = Toml.parse(toml)
        assertFalse("Generated TOML must parse cleanly: ${parsedAst.errors()}", parsedAst.hasErrors())
        assertEquals(true, parsedAst.getBoolean("flags.private_mode"))
        assertEquals(true, parsedAst.getBoolean("flags.enable_quic_proxy"))
        assertEquals(true, parsedAst.getBoolean("flags.disable_quic_input"))

        val imported = TomlImporter.parse(toml).getOrThrow()
        assertEquals(true, imported.enablePrivateMode)
        assertEquals(true, imported.enableQuicProxy)
        assertEquals(true, imported.disableQuicInput)
    }

    @Test
    fun `relay network whitelist emits only when enabled with non-empty entries and restores both fields`() {
        val disabledWithEntries =
            NetworkConfig(
                networkName = "n",
                enableRelayNetworkWhitelist = false,
                relayNetworkWhitelist = listOf("172.16.0.0/12", "net-a"),
            )
        assertFalse(TomlGenerator.generate(disabledWithEntries).contains("relay_network_whitelist"))

        val nullToggleWithEntries =
            NetworkConfig(
                networkName = "n",
                enableRelayNetworkWhitelist = null,
                relayNetworkWhitelist = listOf("172.16.0.0/12"),
            )
        assertFalse(TomlGenerator.generate(nullToggleWithEntries).contains("relay_network_whitelist"))

        val enabledEmpty =
            NetworkConfig(
                networkName = "n",
                enableRelayNetworkWhitelist = true,
                relayNetworkWhitelist = listOf("   ", ""),
            )
        assertFalse(TomlGenerator.generate(enabledEmpty).contains("relay_network_whitelist"))

        val enabled =
            NetworkConfig(
                networkName = "n",
                enableRelayNetworkWhitelist = true,
                relayNetworkWhitelist = listOf("172.16.0.0/12", "office-net"),
            )
        val toml = TomlGenerator.generate(enabled, includeInstanceId = false)
        assertTrue(toml.contains("relay_network_whitelist = \"172.16.0.0/12,office-net\""))

        val imported = TomlImporter.parse(toml).getOrThrow()
        assertEquals(true, imported.enableRelayNetworkWhitelist)
        assertEquals(listOf("172.16.0.0/12", "office-net"), imported.relayNetworkWhitelist)
    }

    @Test
    fun `disable upnp android default is aligned across descriptor generator and round-trip`() {
        assertEquals(true, TomlFlagDescriptors.DISABLE_UPNP.uiDefault)
        assertEquals(false, TomlFlagDescriptors.DISABLE_UPNP.coreDefault)
        assertEquals(true, TomlFlagDescriptors.DISABLE_UPNP.androidDefault)

        val defaultConfig = NetworkConfig(networkName = "n", disableUpnp = null)
        val defaultToml = TomlGenerator.generate(defaultConfig, includeInstanceId = false)
        assertTrue(defaultToml.contains("disable_upnp = true"))
        assertEquals(true, TomlImporter.parse(defaultToml).getOrThrow().disableUpnp)

        val explicitFalse = NetworkConfig(networkName = "n", disableUpnp = false)
        val falseToml = TomlGenerator.generate(explicitFalse, includeInstanceId = false)
        assertTrue(falseToml.contains("disable_upnp = false"))
        assertEquals(false, TomlImporter.parse(falseToml).getOrThrow().disableUpnp)
    }

    @Test
    fun `instance recv bps limit emits unquoted integer and imports both integer and legacy string`() {
        val original = NetworkConfig(networkName = "n", instanceRecvBpsLimit = 10_485_760L)
        val toml = TomlGenerator.generate(original, includeInstanceId = false)
        assertTrue(toml.contains("instance_recv_bps_limit = 10485760"))
        assertFalse(toml.contains("instance_recv_bps_limit = \"10485760\""))

        val parsedAst = Toml.parse(toml)
        assertFalse(parsedAst.hasErrors())
        assertEquals(10_485_760L, parsedAst.getLong("flags.instance_recv_bps_limit"))

        val roundTripped = TomlImporter.parse(toml).getOrThrow()
        assertEquals(10_485_760L, roundTripped.instanceRecvBpsLimit)

        val legacyToml =
            """
            [network_identity]
            network_name = "legacy"
            [flags]
            instance_recv_bps_limit = "2097152"
            """.trimIndent()
        val legacyParsed = TomlImporter.parse(legacyToml).getOrThrow()
        assertEquals(2_097_152L, legacyParsed.instanceRecvBpsLimit)
        assertTrue(TomlGenerator.generate(legacyParsed).contains("instance_recv_bps_limit = 2097152"))

        val invalidLegacyToml =
            """
            [network_identity]
            network_name = "legacy"
            [flags]
            instance_recv_bps_limit = "not-a-number"
            """.trimIndent()
        assertNull(TomlImporter.parse(invalidLegacyToml).getOrThrow().instanceRecvBpsLimit)
    }

    @Test
    fun `inverted flags preserve semantics across generate and import`() {
        val config =
            NetworkConfig(
                networkName = "n",
                disableEncryption = true,
                disableIpv6 = true,
            )
        val toml = TomlGenerator.generate(config, includeInstanceId = false)
        assertTrue(toml.contains("enable_encryption = false"))
        assertTrue(toml.contains("enable_ipv6 = false"))

        val imported = TomlImporter.parse(toml).getOrThrow()
        assertEquals(true, imported.disableEncryption)
        assertEquals(true, imported.disableIpv6)
    }

    @Test
    fun `formatValue preserves java_time temporal literals unquoted`() {
        val offsetDateTime = OffsetDateTime.of(2026, 5, 1, 12, 30, 0, 0, ZoneOffset.UTC)
        val localDateTime = LocalDateTime.of(2026, 5, 1, 12, 30, 0)
        val localDate = LocalDate.of(2026, 5, 1)
        val localTime = LocalTime.of(12, 30, 0)

        assertEquals("2026-05-01T12:30Z", TomlGenerator.formatValue(offsetDateTime))
        assertEquals("2026-05-01T12:30", TomlGenerator.formatValue(localDateTime))
        assertEquals("2026-05-01", TomlGenerator.formatValue(localDate))
        assertEquals("12:30", TomlGenerator.formatValue(localTime))
    }

    @Test
    fun `disabled transports emit empty top-level STUN server lists and round-trip cleanly`() {
        val defaultToml = TomlGenerator.generate(NetworkConfig(networkName = "n"), includeInstanceId = false)
        assertFalse(defaultToml.contains("stun_servers = []"))
        assertFalse(defaultToml.contains("tcp_stun_servers = []"))
        assertFalse(defaultToml.contains("stun_servers_v6 = []"))

        val tcpDisabled = NetworkConfig(networkName = "n", disableTcpHolePunching = true)
        val tcpToml = TomlGenerator.generate(tcpDisabled, includeInstanceId = false)
        assertTrue(tcpToml.lines().contains("tcp_stun_servers = []"))
        assertTrue(tcpToml.indexOf("tcp_stun_servers = []") < tcpToml.indexOf("[network_identity]"))
        assertFalse(tcpToml.lines().contains("stun_servers_v6 = []"))
        assertFalse(tcpToml.lines().contains("stun_servers = []"))
        val tcpRoundTrip = TomlImporter.parseWithWarnings(tcpToml).getOrThrow()
        assertTrue(tcpRoundTrip.warnings.isEmpty())
        assertEquals(true, tcpRoundTrip.config.disableTcpHolePunching)
        assertEquals(tcpToml, TomlGenerator.generate(tcpRoundTrip.config, includeInstanceId = false))

        val ipv6Disabled = NetworkConfig(networkName = "n", disableIpv6 = true)
        val ipv6Toml = TomlGenerator.generate(ipv6Disabled, includeInstanceId = false)
        assertTrue(ipv6Toml.lines().contains("stun_servers_v6 = []"))
        assertTrue(ipv6Toml.indexOf("stun_servers_v6 = []") < ipv6Toml.indexOf("[network_identity]"))
        assertFalse(ipv6Toml.lines().contains("tcp_stun_servers = []"))
        assertFalse(ipv6Toml.lines().contains("stun_servers = []"))
        val ipv6RoundTrip = TomlImporter.parseWithWarnings(ipv6Toml).getOrThrow()
        assertTrue(ipv6RoundTrip.warnings.isEmpty())
        assertEquals(true, ipv6RoundTrip.config.disableIpv6)
        assertEquals(ipv6Toml, TomlGenerator.generate(ipv6RoundTrip.config, includeInstanceId = false))

        val p2pDisabled = NetworkConfig(networkName = "n", disableP2p = true)
        val p2pToml = TomlGenerator.generate(p2pDisabled, includeInstanceId = false)
        assertTrue(p2pToml.lines().contains("stun_servers = []"))
        assertTrue(p2pToml.lines().contains("tcp_stun_servers = []"))
        assertTrue(p2pToml.lines().contains("stun_servers_v6 = []"))
        assertTrue(p2pToml.indexOf("stun_servers_v6 = []") < p2pToml.indexOf("[network_identity]"))
        val p2pRoundTrip = TomlImporter.parseWithWarnings(p2pToml).getOrThrow()
        assertTrue(p2pRoundTrip.warnings.isEmpty())
        assertEquals(true, p2pRoundTrip.config.disableP2p)
        assertEquals(p2pToml, TomlGenerator.generate(p2pRoundTrip.config, includeInstanceId = false))
    }

    @Test
    fun `explicit runtime instanceName overrides instance_name while preserving network_identity and export default`() {
        val config =
            NetworkConfig(
                networkName = "office-mesh",
                networkSecret = "s3cret",
                instanceId = "node-uuid-1",
            )

        val runtimeToml = TomlGenerator.generate(config, instanceName = "saved-net-uuid-42")
        val runtimeAst = Toml.parse(runtimeToml)
        assertFalse("Runtime TOML must parse cleanly: ${runtimeAst.errors()}", runtimeAst.hasErrors())
        assertEquals("saved-net-uuid-42", runtimeAst.getString("instance_name"))
        assertEquals("office-mesh", runtimeAst.getString("network_identity.network_name"))
        assertEquals("s3cret", runtimeAst.getString("network_identity.network_secret"))

        // Export path (no explicit instanceName) keeps human-readable config.networkName.
        val exportedToml = TomlGenerator.generate(config, includeInstanceId = false)
        val exportedAst = Toml.parse(exportedToml)
        assertFalse("Exported TOML must parse cleanly: ${exportedAst.errors()}", exportedAst.hasErrors())
        assertEquals("office-mesh", exportedAst.getString("instance_name"))
        assertEquals("office-mesh", exportedAst.getString("network_identity.network_name"))

        // Blank instanceName falls back to config.networkName.
        val blankFallbackAst = Toml.parse(TomlGenerator.generate(config, instanceName = "   "))
        assertEquals("office-mesh", blankFallbackAst.getString("instance_name"))
    }

    @Test
    fun `default listeners omit wg while custom wg listener serializes unchanged`() {
        val defaultConfig = NetworkConfig(networkName = "mobile-mesh")
        assertEquals(
            listOf("tcp://0.0.0.0:11010", "udp://0.0.0.0:11010"),
            defaultConfig.listenerUrls,
        )

        val defaultAst = Toml.parse(TomlGenerator.generate(defaultConfig, includeInstanceId = false))
        assertFalse("Default TOML must parse cleanly: ${defaultAst.errors()}", defaultAst.hasErrors())
        val defaultListeners = defaultAst.getArray("listeners")
        assertEquals(2, defaultListeners?.size())
        assertEquals("tcp://0.0.0.0:11010", defaultListeners?.getString(0))
        assertEquals("udp://0.0.0.0:11010", defaultListeners?.getString(1))

        val emptyFallbackAst =
            Toml.parse(
                TomlGenerator.generate(
                    NetworkConfig(networkName = "mobile-mesh", listenerUrls = emptyList()),
                    includeInstanceId = false,
                ),
            )
        assertFalse("Fallback TOML must parse cleanly: ${emptyFallbackAst.errors()}", emptyFallbackAst.hasErrors())
        val fallbackListeners = emptyFallbackAst.getArray("listeners")
        assertEquals(2, fallbackListeners?.size())
        assertEquals("tcp://0.0.0.0:11010", fallbackListeners?.getString(0))
        assertEquals("udp://0.0.0.0:11010", fallbackListeners?.getString(1))

        val customWgConfig =
            NetworkConfig(
                networkName = "mobile-mesh",
                listenerUrls = listOf("tcp://0.0.0.0:11010", "udp://0.0.0.0:11010", "wg://0.0.0.0:11011"),
            )
        val customWgToml = TomlGenerator.generate(customWgConfig, includeInstanceId = false)
        val customWgRoundTrip = TomlImporter.parseWithWarnings(customWgToml).getOrThrow()
        assertEquals(customWgConfig.listenerUrls, customWgRoundTrip.config.listenerUrls)
    }
}
