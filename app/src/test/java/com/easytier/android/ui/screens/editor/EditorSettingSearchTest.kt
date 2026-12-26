package com.easytier.android.ui.screens.editor

import com.easytier.android.core.toml.TomlFlagDescriptors
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.ui.components.applyQuickPrefix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSettingSearchTest {
    @Test
    fun allEditorSettingIdsAreRegistered() {
        val registeredIds = ALL_EDITOR_SETTINGS.map { it.id }.toSet()
        assertEquals(EditorSettingId.entries.toSet(), registeredIds)
    }

    @Test
    fun booleanFlagCategoriesDefineDescriptorsAndSubtitlesMatchingTomlGroups() {
        val flagCategories =
            setOf(
                EditorCategory.CommonFlags,
                EditorCategory.P2pFlags,
                EditorCategory.TransportFlags,
                EditorCategory.SecurityFlags,
            )
        val flagEntries = ALL_EDITOR_SETTINGS.filter { it.category in flagCategories }
        assertEquals(24, flagEntries.size)

        flagEntries.forEach { meta ->
            assertNotNull("Expected booleanFlag on ${meta.id}", meta.booleanFlag)
            assertNotNull("Expected subtitleRes on ${meta.id}", meta.subtitleRes)
        }

        ALL_EDITOR_SETTINGS
            .filterNot { it.category in flagCategories }
            .forEach { meta ->
                assertNull("Unexpected booleanFlag on non-flag setting ${meta.id}", meta.booleanFlag)
            }

        assertEquals(
            listOf(
                TomlFlagDescriptors.LATENCY_FIRST,
                TomlFlagDescriptors.PRIVATE_MODE,
                TomlFlagDescriptors.ENABLE_IPV6,
                TomlFlagDescriptors.MULTI_THREAD,
                TomlFlagDescriptors.NO_TUN,
            ),
            COMMON_FLAG_SETTINGS.map { it.booleanFlag },
        )
        assertEquals(TomlFlagDescriptors.P2P_FLAGS, P2P_FLAG_SETTINGS.map { it.booleanFlag })
        assertEquals(TomlFlagDescriptors.TRANSPORT_FLAGS, TRANSPORT_FLAG_SETTINGS.map { it.booleanFlag })
        assertEquals(TomlFlagDescriptors.SECURITY_FLAGS, SECURITY_FLAG_SETTINGS.map { it.booleanFlag })

        // Verify read/write round-trip and uiDefault fallback for every registered flag descriptor
        val baseConfig = NetworkConfig()
        flagEntries.forEach { meta ->
            val descriptor = requireNotNull(meta.booleanFlag)
            val defaultVal = descriptor.read(baseConfig) ?: descriptor.uiDefault
            val toggled = descriptor.write(baseConfig, !defaultVal)
            assertEquals("Toggle failed for ${meta.id}", !defaultVal, descriptor.read(toggled))
            val restored = descriptor.write(toggled, defaultVal)
            assertEquals("Restore failed for ${meta.id}", defaultVal, descriptor.read(restored))
        }
    }

    @Test
    fun filterMatchesEnglishFlagsAndTomlKeys() {
        val cfg = NetworkConfig()
        val kcpHits = filterEditorSettings("kcp", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.EnableKcpProxy in kcpHits)
        assertTrue(EditorSettingId.DisableKcpInput in kcpHits)

        val peerHits = filterEditorSettings("peer_urls", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.PeerUrls in peerHits)

        val mtuHits = filterEditorSettings("mtu", cfg) { it.id.name }.map { it.id }
        assertEquals(listOf(EditorSettingId.Mtu), mtuHits)
    }

    @Test
    fun filterMatchesMultiTokenAndConfiguredValues() {
        val cfg =
            NetworkConfig(
                peerUrls = listOf("tcp://203.0.113.10:11010"),
                virtualIpv4 = "10.126.126.5",
                portForwards = listOf(PortForwardEntry(bindPort = 8080, dstIp = "10.126.126.2", dstPort = 80)),
            )

        val peerValueHits = filterEditorSettings("203.0.113.10", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.PeerUrls in peerValueHits)

        val ipValueHits = filterEditorSettings("10.126.126.5", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.VirtualIpv4 in ipValueHits)

        val pfValueHits = filterEditorSettings("8080", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.PortForwards in pfValueHits)

        val multiToken =
            filterEditorSettings("打洞 对称", cfg) {
                when (it.id) {
                    EditorSettingId.DisableSymHolePunching -> "禁用对称 NAT 打洞"
                    else -> it.id.name
                }
            }.map { it.id }
        assertEquals(listOf(EditorSettingId.DisableSymHolePunching), multiToken)

        assertTrue(filterEditorSettings("nonexistent_xyz_token", cfg) { it.id.name }.isEmpty())
    }

    @Test
    fun quickPrefixHelperWorks() {
        assertEquals("udp://1.2.3.4:11010", applyQuickPrefix("1.2.3.4:11010", "udp://"))
        assertEquals("wg://1.2.3.4:11010", applyQuickPrefix("tcp://1.2.3.4:11010", "wg://"))
        assertEquals("wss://relay.example.com", applyQuickPrefix("  ws://relay.example.com", "wss://"))
    }

    @Test
    fun bitratePreviewAndModifiedFlagCountersWork() {
        assertEquals("100 Mbps (12.5 MB/s)", formatBitratePreview(100_000_000L))
        assertEquals("8 Mbps (1 MB/s)", formatBitratePreview(8_000_000L))
        assertEquals("500 Kbps (62.5 KB/s)", formatBitratePreview(500_000L))

        val defaultCfg = NetworkConfig()
        assertEquals(0, countModifiedP2pFlags(defaultCfg))
        assertEquals(0, countModifiedTransportFlags(defaultCfg))
        assertEquals(0, countModifiedSecurityFlags(defaultCfg))

        val modifiedCfg =
            NetworkConfig(
                disableP2p = true,
                p2pOnly = true,
                enableKcpProxy = true,
                bindDevice = false,
                disableEncryption = true,
            )
        assertEquals(2, countModifiedP2pFlags(modifiedCfg))
        assertEquals(1, countModifiedTransportFlags(modifiedCfg))
        assertEquals(2, countModifiedSecurityFlags(modifiedCfg))
    }

    @Test
    fun modifiedP2pFlagCounterCoversEveryFlagCombination() {
        val explicitDefaults =
            NetworkConfig(
                disableP2p = false,
                p2pOnly = false,
                lazyP2p = true,
                needP2p = false,
                disableUdpHolePunching = false,
                disableTcpHolePunching = false,
                disableSymHolePunching = false,
                disableUpnp = true,
                disableRelayData = false,
                relayAllPeerRpc = false,
            )
        assertEquals(0, countModifiedP2pFlags(explicitDefaults))

        val singleModified =
            listOf(
                NetworkConfig(disableP2p = true),
                NetworkConfig(p2pOnly = true),
                NetworkConfig(lazyP2p = false),
                NetworkConfig(needP2p = true),
                NetworkConfig(disableUdpHolePunching = true),
                NetworkConfig(disableTcpHolePunching = true),
                NetworkConfig(disableSymHolePunching = true),
                NetworkConfig(disableUpnp = false),
                NetworkConfig(disableRelayData = true),
                NetworkConfig(relayAllPeerRpc = true),
            )
        singleModified.forEach { cfg ->
            assertEquals(1, countModifiedP2pFlags(cfg))
        }

        val allModified =
            NetworkConfig(
                disableP2p = true,
                p2pOnly = true,
                lazyP2p = false,
                needP2p = true,
                disableUdpHolePunching = true,
                disableTcpHolePunching = true,
                disableSymHolePunching = true,
                disableUpnp = false,
                disableRelayData = true,
                relayAllPeerRpc = true,
            )
        assertEquals(10, countModifiedP2pFlags(allModified))
    }

    @Test
    fun modifiedTransportAndSecurityFlagCountersCoverEveryFlagCombination() {
        val explicitDefaults =
            NetworkConfig(
                enableKcpProxy = false,
                disableKcpInput = false,
                enableQuicProxy = false,
                disableQuicInput = false,
                useSmoltcp = false,
                enableUdpBroadcastRelay = false,
                disableEncryption = false,
                bindDevice = true,
                proxyForwardBySystem = false,
            )
        assertEquals(0, countModifiedTransportFlags(explicitDefaults))
        assertEquals(0, countModifiedSecurityFlags(explicitDefaults))

        val singleTransport =
            listOf(
                NetworkConfig(enableKcpProxy = true),
                NetworkConfig(disableKcpInput = true),
                NetworkConfig(enableQuicProxy = true),
                NetworkConfig(disableQuicInput = true),
                NetworkConfig(useSmoltcp = true),
                NetworkConfig(enableUdpBroadcastRelay = true),
            )
        singleTransport.forEach { cfg ->
            assertEquals(1, countModifiedTransportFlags(cfg))
        }

        val allTransport =
            NetworkConfig(
                enableKcpProxy = true,
                disableKcpInput = true,
                enableQuicProxy = true,
                disableQuicInput = true,
                useSmoltcp = true,
                enableUdpBroadcastRelay = true,
            )
        assertEquals(6, countModifiedTransportFlags(allTransport))

        val singleSecurity =
            listOf(
                NetworkConfig(disableEncryption = true),
                NetworkConfig(bindDevice = false),
                NetworkConfig(proxyForwardBySystem = true),
            )
        singleSecurity.forEach { cfg ->
            assertEquals(1, countModifiedSecurityFlags(cfg))
        }

        val allSecurity =
            NetworkConfig(
                disableEncryption = true,
                bindDevice = false,
                proxyForwardBySystem = true,
            )
        assertEquals(3, countModifiedSecurityFlags(allSecurity))
    }

    @Test
    fun filterMatchesUpdatedConfiguredValuesOnNewQuery() {
        val initial = NetworkConfig(networkName = "alpha-net", hostname = "node-old")
        assertTrue(
            EditorSettingId.NetworkName in filterEditorSettings("alpha-net", initial) { it.id.name }.map { it.id },
        )

        val updated =
            initial.copy(
                networkName = "beta-mesh",
                hostname = "node-new",
                tldDnsZone = "corp.internal",
            )
        assertTrue(
            EditorSettingId.NetworkName in filterEditorSettings("beta-mesh", updated) { it.id.name }.map { it.id },
        )
        assertTrue(
            EditorSettingId.NetworkName !in filterEditorSettings("alpha-net", updated) { it.id.name }.map { it.id },
        )
        assertTrue(
            EditorSettingId.Hostname in filterEditorSettings("node-new", updated) { it.id.name }.map { it.id },
        )
        assertTrue(
            EditorSettingId.DnsZone in filterEditorSettings("corp.internal", updated) { it.id.name }.map { it.id },
        )
    }

    @Test
    fun filterMatchesPeerSubnetSettingsAndConfiguredExcludedCidrs() {
        val cfg =
            NetworkConfig(
                acceptPeerSubnets = false,
                excludedPeerSubnets = listOf("192.168.10.0/24", "10.200.0.0/16"),
            )

        val acceptHits = filterEditorSettings("accept_peer_subnets", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.AcceptPeerSubnets in acceptHits)

        val excludedKeywordHits = filterEditorSettings("excluded_peer_subnets", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.ExcludedPeerSubnets in excludedKeywordHits)

        val cidrValueHits = filterEditorSettings("192.168.10.0/24", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.ExcludedPeerSubnets in cidrValueHits)

        val chineseHits = filterEditorSettings("排除 子网", cfg) { it.id.name }.map { it.id }
        assertTrue(EditorSettingId.ExcludedPeerSubnets in chineseHits)
    }
}
