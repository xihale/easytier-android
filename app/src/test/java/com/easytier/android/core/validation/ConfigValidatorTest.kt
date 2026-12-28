package com.easytier.android.core.validation

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ConfigValidator] 纯 JVM 单元测试（无 Android 依赖）。
 */
class ConfigValidatorTest {
    @Test
    fun `default valid config produces no errors`() {
        val errors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "office",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        assertTrue("Expected no errors, got $errors", errors.isEmpty())
    }

    @Test
    fun `public server mode rejects blank and invalid publicServerUrl`() {
        val blankErr =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "office",
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = "   ",
                ),
            )
        assertEquals(ValidationError.EmptyPublicServerUrl, blankErr[ConfigValidator.PUBLIC_SERVER_URL])

        val invalidErr =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "office",
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = "not-a-uri",
                ),
            )
        assertEquals(ValidationError.InvalidPublicServerUrl, invalidErr[ConfigValidator.PUBLIC_SERVER_URL])

        val standaloneOk =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "office",
                    networkingMethod = NetworkingMethod.Standalone,
                    dhcp = false,
                    virtualIpv4 = "10.126.126.1",
                    publicServerUrl = null,
                ),
            )
        assertTrue(standaloneOk.isEmpty())
    }

    @Test
    fun `standalone mode rejects dhcp enabled and passes with static ipv4`() {
        val standaloneDhcp =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "solo",
                    networkingMethod = NetworkingMethod.Standalone,
                    dhcp = true,
                ),
            )
        assertEquals(ValidationError.StandaloneDhcpNotAllowed, standaloneDhcp[ConfigValidator.DHCP])
        assertEquals(0, ConfigValidator.tabIndexForField(ConfigValidator.DHCP))

        val standaloneStatic =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "solo",
                    networkingMethod = NetworkingMethod.Standalone,
                    dhcp = false,
                    virtualIpv4 = "10.126.126.1",
                    networkLength = 24,
                ),
            )
        assertTrue("Expected no errors, got $standaloneStatic", standaloneStatic.isEmpty())
    }

    @Test
    fun `blank and duplicate network names are rejected`() {
        val blankErrors = ConfigValidator.validate(NetworkConfig(networkName = "   "))
        assertEquals(ValidationError.EmptyNetworkName, blankErrors[ConfigValidator.NETWORK_NAME])

        val dupErrors =
            ConfigValidator.validate(
                config = NetworkConfig(networkName = " office "),
                existingNetworkNames = setOf("office", "home"),
            )
        assertEquals(ValidationError.DuplicateNetworkName("office"), dupErrors[ConfigValidator.NETWORK_NAME])
    }

    @Test
    fun `static virtualIpv4 requires valid IPv4 and prefix length when dhcp is false`() {
        val blankIp =
            ConfigValidator.validate(
                NetworkConfig(networkName = "net", dhcp = false, virtualIpv4 = "  ", networkLength = 24),
            )
        assertEquals(ValidationError.EmptyVirtualIpv4, blankIp[ConfigValidator.VIRTUAL_IPV4])

        val badIp =
            ConfigValidator.validate(
                NetworkConfig(networkName = "net", dhcp = false, virtualIpv4 = "10.126.999.1", networkLength = 24),
            )
        assertEquals(ValidationError.InvalidIpv4, badIp[ConfigValidator.VIRTUAL_IPV4])

        val badPrefix =
            ConfigValidator.validate(
                NetworkConfig(networkName = "net", dhcp = false, virtualIpv4 = "10.126.126.1", networkLength = 33),
            )
        assertEquals(
            ValidationError.NumberOutOfRange(0L, 32L),
            badPrefix[ConfigValidator.NETWORK_LENGTH],
        )

        val validStatic =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "net",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    dhcp = false,
                    virtualIpv4 = "10.126.126.1",
                    networkLength = 24,
                ),
            )
        assertTrue(validStatic.isEmpty())

        // dhcp == true ignores blank/invalid virtualIpv4
        val dhcpOn =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "net",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    dhcp = true,
                    virtualIpv4 = "not-an-ip",
                    networkLength = 99,
                ),
            )
        assertTrue(dhcpOn.isEmpty())
    }

    @Test
    fun `optional numeric fields allow null and validate ranges when set`() {
        assertTrue(
            ConfigValidator
                .validate(
                    NetworkConfig(
                        networkName = "n",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        mtu = null,
                        instanceRecvBpsLimit = null,
                    ),
                ).isEmpty(),
        )
        assertTrue(
            ConfigValidator
                .validate(
                    NetworkConfig(
                        networkName = "n",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        mtu = 400,
                        instanceRecvBpsLimit = 0L,
                    ),
                ).isEmpty(),
        )
        assertTrue(
            ConfigValidator
                .validate(
                    NetworkConfig(
                        networkName = "n",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        mtu = 1380,
                        instanceRecvBpsLimit = 100_000_000L,
                    ),
                ).isEmpty(),
        )

        val lowMtu = ConfigValidator.validate(NetworkConfig(networkName = "n", mtu = 399))
        assertEquals(ValidationError.NumberOutOfRange(400L, 1380L), lowMtu[ConfigValidator.MTU])

        val highMtu = ConfigValidator.validate(NetworkConfig(networkName = "n", mtu = 1500))
        assertEquals(ValidationError.NumberOutOfRange(400L, 1380L), highMtu[ConfigValidator.MTU])

        val negBps = ConfigValidator.validate(NetworkConfig(networkName = "n", instanceRecvBpsLimit = -1L))
        assertEquals(ValidationError.NumberOutOfRange(0L, Long.MAX_VALUE), negBps[ConfigValidator.RECV_BPS_LIMIT])
    }

    @Test
    fun `port forward entries validate bindIp dstIp and 1 to 65535 ports`() {
        val defaultEntryErrors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "n",
                    portForwards = listOf(PortForwardEntry()),
                ),
            )
        assertFalse(ConfigValidator.pfBindIp(0) in defaultEntryErrors)
        assertEquals(ValidationError.InvalidPort, defaultEntryErrors[ConfigValidator.pfBindPort(0)])
        assertEquals(ValidationError.EmptyDstIp, defaultEntryErrors[ConfigValidator.pfDstIp(0)])
        assertEquals(ValidationError.InvalidPort, defaultEntryErrors[ConfigValidator.pfDstPort(0)])

        val invalidEntries =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "n",
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "", bindPort = 65536, dstIp = "bad-ip", dstPort = -5),
                        ),
                ),
            )
        assertEquals(ValidationError.EmptyBindIp, invalidEntries[ConfigValidator.pfBindIp(0)])
        assertEquals(ValidationError.InvalidPort, invalidEntries[ConfigValidator.pfBindPort(0)])
        assertEquals(ValidationError.InvalidDstIp, invalidEntries[ConfigValidator.pfDstIp(0)])
        assertEquals(ValidationError.InvalidPort, invalidEntries[ConfigValidator.pfDstPort(0)])

        val validEntries =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "n",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8080, dstIp = "10.126.126.2", dstPort = 80),
                            PortForwardEntry(bindIp = "[::]", bindPort = 443, dstIp = "[fd00::1]", dstPort = 8443, proto = "udp"),
                        ),
                ),
            )
        assertTrue(validEntries.isEmpty())
    }

    @Test
    fun `peer and listener URI validator checks scheme host and port`() {
        val validUris =
            listOf(
                "tcp://public.easytier.cn:11010",
                "udp://0.0.0.0:11010",
                "wg://0.0.0.0:11011",
                "ws://relay.example.com:11011/ws",
                "wss://relay.example.com/easytier",
                "tcp://[::]:11010",
                "tcp://[2001:db8::1]:11010",
                "ring://local-node",
            )
        validUris.forEach { assertTrue("Should accept $it", ConfigValidator.isValidUri(it)) }

        val invalidUris =
            listOf(
                "",
                "   ",
                "1.2.3.4:11010",
                "://1.2.3.4:11010",
                "tcp://",
                "tcp://:11010",
                "tcp://host:0",
                "tcp://host:65536",
                "tcp://host:abc",
                "tcp://bad host:11010",
                "123://host:11010",
                "tcp://999.999.1.1:11010",
                "tcp://[::1",
                "tcp://[not-ipv6]:11010",
            )
        invalidUris.forEach { assertFalse("Should reject $it", ConfigValidator.isValidUri(it)) }
    }

    @Test
    fun `proxy CIDR validator accepts single CIDR and mapped CIDR`() {
        val valid =
            listOf(
                "10.0.0.0/24",
                "192.168.1.0/24->10.10.1.0/24",
                "172.16.1.0/24 -> 10.0.0.0/24",
                "fd00::/64",
                "fd00::/64->fd01::/64",
            )
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidProxyCidr(it)) }

        val invalid =
            listOf(
                "",
                "10.0.0.1",
                "10.0.0.0/33",
                "10.0.0.0/24->",
                "->10.0.0.0/24",
                "10.0.0.0/24->fd00::/64",
                "10.0.0.0/24->10.0.1.0/24->10.0.2.0/24",
                "not-a-cidr",
            )
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidProxyCidr(it)) }
    }

    @Test
    fun `manual route CIDR validator checks IPv4 and IPv6 prefix bounds`() {
        val valid = listOf("0.0.0.0/0", "10.147.0.0/16", "192.168.1.1/32", "::/0", "2001:db8::/32", "fd00::1/128")
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidCidr(it)) }

        val invalid = listOf("", "10.0.0.1", "10.0.0.0/33", "10.0.0.0/08", "256.0.0.0/8", "fd00::/129", "10.0.0.0/24/8")
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidCidr(it)) }
    }

    @Test
    fun `relay whitelist validator accepts network names, wildcards, and CIDR entries`() {
        val valid =
            listOf(
                "*",
                "my-network",
                "office_net",
                "corp.prod",
                "172.16.0.0/12",
                "fd00::/8",
                "corp-*",
                "my-net-*",
                "net-?",
                "prod_*",
            )
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidRelayWhitelistEntry(it)) }

        val invalid = listOf("", "   ", "10.0.0.0/99", "a,b", "bad entry", "bad/name")
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidRelayWhitelistEntry(it)) }
    }

    @Test
    fun `exit node IP validator accepts IPv4 and IPv6 addresses only`() {
        val valid = listOf("10.126.126.1", "0.0.0.0", "255.255.255.255", "::1", "2001:db8::1", "::ffff:192.0.2.1")
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidIp(it)) }

        val invalid = listOf("", "10.126.126.1/24", "10.126.126.256", "01.2.3.4", "exit.example.com", "2001:db8:::1")
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidIp(it)) }
    }

    @Test
    fun `validate checks all list fields in NetworkConfig and maps tabs accurately`() {
        val broken =
            NetworkConfig(
                networkName = "mesh",
                networkingMethod = NetworkingMethod.Manual,
                peerUrls = listOf("not-a-uri"),
                listenerUrls = listOf("bad-listener"),
                proxyCidrs = listOf("bad-proxy"),
                enableManualRoutes = true,
                routes = listOf("bad-route"),
                enableRelayNetworkWhitelist = true,
                relayNetworkWhitelist = listOf("bad entry"),
                exitNodes = listOf("not-an-ip"),
            )
        val errors = ConfigValidator.validate(broken)
        assertEquals(ValidationError.InvalidPeerUrl, errors[ConfigValidator.PEER_URLS])
        assertEquals(ValidationError.InvalidListenerUrl, errors[ConfigValidator.LISTENER_URLS])
        assertEquals(ValidationError.InvalidProxyCidr, errors[ConfigValidator.PROXY_CIDRS])
        assertEquals(ValidationError.InvalidCidr, errors[ConfigValidator.ROUTES])
        assertEquals(ValidationError.InvalidWhitelistEntry, errors[ConfigValidator.RELAY_WHITELIST])
        assertEquals(ValidationError.InvalidIpAddress, errors[ConfigValidator.EXIT_NODES])

        assertEquals(0, ConfigValidator.tabIndexForField(ConfigValidator.NETWORK_NAME))
        assertEquals(0, ConfigValidator.tabIndexForField(ConfigValidator.VIRTUAL_IPV4))
        assertEquals(0, ConfigValidator.tabIndexForField(ConfigValidator.PEER_URLS))
        assertEquals(1, ConfigValidator.tabIndexForField(ConfigValidator.MTU))
        assertEquals(1, ConfigValidator.tabIndexForField(ConfigValidator.EXCLUDED_PEER_SUBNETS))
        assertEquals(1, ConfigValidator.tabIndexForField(ConfigValidator.EXIT_NODES))
        assertEquals(1, ConfigValidator.tabIndexForField(ConfigValidator.RECV_BPS_LIMIT))
        assertEquals(2, ConfigValidator.tabIndexForField(ConfigValidator.pfDstIp(0)))
        assertEquals(2, ConfigValidator.tabIndexForField(ConfigValidator.pfBindPort(3)))
    }

    @Test
    fun `excluded peer subnet validator rejects malformed CIDRs, default routes, and reserved ranges`() {
        val valid =
            listOf(
                "192.168.1.0/24",
                "192.168.1.42/24",
                "10.0.0.0/8",
                "172.16.10.0/24",
                "10.20.30.40/32",
                "192.168.1.0/24->10.20.30.0/24",
            )
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidExcludedPeerSubnet(it)) }

        val invalid =
            listOf(
                "",
                "   ",
                "not-a-cidr",
                "192.168.1.1",
                "0.0.0.0/0",
                "0.0.0.0/1",
                "128.0.0.0/1",
                "10.0.0.0/7",
                "0.0.0.0/8",
                "127.0.0.0/8",
                "169.254.0.0/16",
                "224.0.0.0/4",
                "240.0.0.0/4",
                "fd00::/64",
            )
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidExcludedPeerSubnet(it)) }

        val defaultRouteErrors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    excludedPeerSubnets = listOf("0.0.0.0/0"),
                ),
            )
        assertEquals(
            ValidationError.InvalidExcludedPeerSubnet,
            defaultRouteErrors[ConfigValidator.EXCLUDED_PEER_SUBNETS],
        )

        val validConfigErrors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    excludedPeerSubnets = listOf("192.168.1.42/24", "10.50.0.0/16"),
                ),
            )
        assertTrue(validConfigErrors.isEmpty())
    }

    @Test
    fun `isValidExitNodeIp accepts non-zero IPv4 only and rejects zero address and IPv6`() {
        val valid = listOf("10.126.126.1", " 10.126.126.1 ", "192.168.1.1", "255.255.255.255")
        valid.forEach { assertTrue("Should accept $it", ConfigValidator.isValidExitNodeIp(it)) }

        val invalid =
            listOf(
                "",
                "   ",
                "0.0.0.0",
                " 0.0.0.0 ",
                "::1",
                "2001:db8::1",
                "::ffff:192.0.2.1",
                "10.126.126.1/24",
                "10.126.126.256",
                "exit.example.com",
            )
        invalid.forEach { assertFalse("Should reject $it", ConfigValidator.isValidExitNodeIp(it)) }
    }

    @Test
    fun `validate rejects zero IPv4, IPv6, and blank-trimmed invalid exitNodes`() {
        val invalidCases = listOf("0.0.0.0", " 0.0.0.0 ", "2001:db8::1", "::1", "   ", " 10.126.126.256 ")
        invalidCases.forEach { entry ->
            val errors =
                ConfigValidator.validate(
                    NetworkConfig(
                        networkName = "mesh",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        exitNodes = listOf(entry),
                    ),
                )
            assertEquals("Expected InvalidIpAddress for '$entry'", ValidationError.InvalidIpAddress, errors[ConfigValidator.EXIT_NODES])
        }

        val validErrors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    exitNodes = listOf("10.126.126.1", " 10.126.126.2 "),
                ),
            )
        assertTrue("Expected no errors, got $validErrors", validErrors.isEmpty())
    }

    @Test
    fun `validate rejects simultaneous local exit node hosting and remote exit nodes`() {
        val conflictErrors =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    enableExitNode = true,
                    exitNodes = listOf("10.126.126.1"),
                ),
            )
        assertEquals(ValidationError.ExitNodeConflict, conflictErrors[ConfigValidator.ENABLE_EXIT_NODE])
        assertEquals(0, ConfigValidator.tabIndexForField(ConfigValidator.ENABLE_EXIT_NODE))
        assertFalse(ConfigValidator.EXIT_NODES in conflictErrors)

        val clearedRemote =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    enableExitNode = true,
                    exitNodes = emptyList(),
                ),
            )
        assertTrue("Clearing remote exit nodes should resolve conflict", clearedRemote.isEmpty())

        val clearedLocal =
            ConfigValidator.validate(
                NetworkConfig(
                    networkName = "mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    enableExitNode = false,
                    exitNodes = listOf("10.126.126.1"),
                ),
            )
        assertTrue("Disabling local exit node should resolve conflict", clearedLocal.isEmpty())
    }
}
