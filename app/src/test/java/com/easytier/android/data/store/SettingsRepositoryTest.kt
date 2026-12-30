package com.easytier.android.data.store

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.util.DnsServers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {
    private lateinit var repoScope: CoroutineScope
    private lateinit var repo: SettingsRepository

    @Before
    fun setUp() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            repo = SettingsRepository(context, scope = repoScope)
            repo.setVpnEnabled(true)
            repo.setSocks5(enabled = false, port = 1080)
            withTimeout(15_000) {
                repo.settings.first { it.enableVpn && !it.enableSocks5 && it.socks5Port == 1080 }
            }
            Unit
        }

    @After
    fun tearDown() =
        runBlocking {
            repoScope.coroutineContext[Job]?.cancelAndJoin()
            Unit
        }

    @Test
    fun `disableVpnWithSocks5 atomically disables VPN and enables SOCKS5 in one emission`() =
        runBlocking {
            val initial = withTimeout(15_000) { repo.settings.first() }
            assertTrue(initial.enableVpn)
            assertFalse(initial.enableSocks5)
            assertEquals(1080, initial.socks5Port)

            val emissions = mutableListOf<AppSettings>()
            val collectJob =
                launch {
                    repo.settings.collect { emissions.add(it) }
                }
            // Wait for initial replay emission
            withTimeout(15_000) {
                while (emissions.isEmpty()) kotlinx.coroutines.delay(10)
            }

            repo.disableVpnWithSocks5()

            withTimeout(15_000) {
                while (emissions.size < 2) kotlinx.coroutines.delay(10)
            }
            collectJob.cancel()

            assertEquals(2, emissions.size)
            assertFalse(emissions[1].enableVpn)
            assertTrue(emissions[1].enableSocks5)
            assertEquals(1080, emissions[1].socks5Port)
        }

    @Test
    fun `disableVpnWithSocks5 preserves custom port and allows manual SOCKS5 disable later`() =
        runBlocking {
            repo.setSocks5(enabled = false, port = 2080)
            val afterPort = withTimeout(15_000) { repo.settings.first { it.socks5Port == 2080 } }
            assertTrue(afterPort.enableVpn)
            assertFalse(afterPort.enableSocks5)

            repo.disableVpnWithSocks5()
            val afterDisable = withTimeout(15_000) { repo.settings.first { !it.enableVpn } }
            assertFalse(afterDisable.enableVpn)
            assertTrue(afterDisable.enableSocks5)
            assertEquals(2080, afterDisable.socks5Port)

            repo.setSocks5(enabled = false, port = 2080)
            val afterManualOff = withTimeout(15_000) { repo.settings.first { !it.enableSocks5 } }
            assertFalse(afterManualOff.enableVpn)
            assertFalse(afterManualOff.enableSocks5)
            assertEquals(2080, afterManualOff.socks5Port)
        }

    @Test
    fun `setVpnEnabled true re-enables VPN without disabling SOCKS5`() =
        runBlocking {
            repo.disableVpnWithSocks5()
            withTimeout(15_000) { repo.settings.first { !it.enableVpn && it.enableSocks5 } }

            repo.setVpnEnabled(true)
            val reenabled = withTimeout(15_000) { repo.settings.first { it.enableVpn } }
            assertTrue(reenabled.enableVpn)
            assertTrue(reenabled.enableSocks5)
        }

    @Test
    fun `allowAutomationIntents defaults to false and persists changes`() =
        runBlocking {
            val initial = withTimeout(15_000) { repo.settings.first() }
            assertFalse(initial.allowAutomationIntents)

            repo.setAllowAutomationIntents(true)
            val enabled = withTimeout(15_000) { repo.settings.first { it.allowAutomationIntents } }
            assertTrue(enabled.allowAutomationIntents)

            repo.setAllowAutomationIntents(false)
            val disabled = withTimeout(15_000) { repo.settings.first { !it.allowAutomationIntents } }
            assertFalse(disabled.allowAutomationIntents)
        }

    @Test
    fun `initialSettings does not read SharedPreferences on caller thread and uses preloaded boot theme`() =
        runBlocking {
            // Stop the per-test repository collector and suppress cross-test EasyTierApp IO sync
            // while testing the process-wide boot cache.
            SettingsRepository.disableBootCacheSyncForTest = true
            repoScope.coroutineContext[Job]?.cancelAndJoin()
            try {
                val baseContext = ApplicationProvider.getApplicationContext<Context>()
                SettingsRepository.clearBootThemeCacheForTest()
                baseContext
                    .getSharedPreferences(SettingsRepository.BOOT_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(SettingsRepository.BOOT_THEME_KEY, "dark")
                    .commit()

                val callerThread = Thread.currentThread()
                val callerThreadPrefsCalls = AtomicInteger(0)
                val trackingContext =
                    object : ContextWrapper(baseContext) {
                        override fun getApplicationContext(): Context = this

                        override fun getSharedPreferences(
                            name: String?,
                            mode: Int,
                        ): SharedPreferences {
                            if (Thread.currentThread() == callerThread) {
                                callerThreadPrefsCalls.incrementAndGet()
                            }
                            return super.getSharedPreferences(name, mode)
                        }
                    }

                val coldDispatcher = StandardTestDispatcher()
                val coldScope = CoroutineScope(SupervisorJob() + coldDispatcher)
                try {
                    val coldRepo =
                        SettingsRepository(
                            trackingContext,
                            scope = coldScope,
                            ioDispatcher = coldDispatcher,
                        )
                    // Before preload completes, initialSettings() returns default without reading SharedPreferences
                    assertEquals("system", coldRepo.initialSettings().themeMode)
                    assertEquals(0, callerThreadPrefsCalls.get())

                    // Simulate EasyTierApp.onCreate() IO preload
                    SettingsRepository.preloadBootThemeForTest(baseContext)
                    assertEquals("dark", coldRepo.initialSettings().themeMode)
                    assertEquals(0, callerThreadPrefsCalls.get())
                } finally {
                    coldScope.cancel()
                    SettingsRepository.clearBootThemeCacheForTest()
                }
            } finally {
                SettingsRepository.disableBootCacheSyncForTest = false
            }
        }

    @Test
    fun `setThemeMode persists to DataStore and updates initialSettings cache`() =
        runBlocking {
            repo.setThemeMode("light")
            val updated = withTimeout(15_000) { repo.settings.first { it.themeMode == "light" } }
            assertEquals("light", updated.themeMode)
            assertEquals("light", repo.initialSettings().themeMode)

            val bootPrefs =
                ApplicationProvider
                    .getApplicationContext<Context>()
                    .getSharedPreferences(SettingsRepository.BOOT_PREFS_NAME, Context.MODE_PRIVATE)
            assertEquals("light", bootPrefs.getString(SettingsRepository.BOOT_THEME_KEY, null))

            repo.setThemeMode("system")
            withTimeout(15_000) { repo.settings.first { it.themeMode == "system" } }
            Unit
        }

    @Test
    fun `keepAwakeOnWirelessDebugging defaults to false and persists explicit overrides`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val freshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val freshRepo = SettingsRepository(context, scope = freshScope)
            try {
                val initialSnapshot = freshRepo.initialSettings()
                assertFalse(initialSnapshot.keepAwakeOnWirelessDebugging)
                assertTrue(initialSnapshot.keepAwakeWhileCharging)
                assertEquals(10, initialSnapshot.idleSleepMinutes)

                val initial = withTimeout(15_000) { repo.settings.first() }
                assertFalse(initial.keepAwakeOnWirelessDebugging)
                assertTrue(initial.keepAwakeWhileCharging)
                assertEquals(10, initial.idleSleepMinutes)

                repo.setKeepAwakeOnWirelessDebugging(true)
                val enabled = withTimeout(15_000) { repo.settings.first { it.keepAwakeOnWirelessDebugging } }
                assertTrue(enabled.keepAwakeOnWirelessDebugging)

                repo.setKeepAwakeOnWirelessDebugging(false)
                val disabled = withTimeout(15_000) { repo.settings.first { !it.keepAwakeOnWirelessDebugging } }
                assertFalse(disabled.keepAwakeOnWirelessDebugging)
            } finally {
                freshScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `quickTileAdded defaults to false and persists changes`() =
        runBlocking {
            val initial = withTimeout(15_000) { repo.settings.first() }
            assertFalse(initial.quickTileAdded)

            repo.setQuickTileAdded(true)
            val added = withTimeout(15_000) { repo.settings.first { it.quickTileAdded } }
            assertTrue(added.quickTileAdded)

            repo.setQuickTileAdded(false)
            val removed = withTimeout(15_000) { repo.settings.first { !it.quickTileAdded } }
            assertFalse(removed.quickTileAdded)
        }

    @Test
    fun `resetDnsServers restores default encrypted servers from custom and empty states`() =
        runBlocking {
            val customServers = listOf("https://dns.alidns.com/dns-query")
            repo.setDnsServers(customServers)
            val afterCustom = withTimeout(15_000) { repo.settings.first { it.dnsServers == customServers } }
            assertEquals(customServers, afterCustom.dnsServers)

            repo.resetDnsServers()
            val afterResetFromCustom =
                withTimeout(15_000) { repo.settings.first { it.dnsServers == DnsServers.DEFAULT_SERVERS } }
            assertEquals(DnsServers.DEFAULT_SERVERS, afterResetFromCustom.dnsServers)

            repo.setDnsServers(emptyList())
            val afterEmpty = withTimeout(15_000) { repo.settings.first { it.dnsServers.isEmpty() } }
            assertTrue(afterEmpty.dnsServers.isEmpty())

            repo.resetDnsServers()
            val afterResetFromEmpty =
                withTimeout(15_000) { repo.settings.first { it.dnsServers == DnsServers.DEFAULT_SERVERS } }
            assertEquals(DnsServers.DEFAULT_SERVERS, afterResetFromEmpty.dnsServers)
        }

    private suspend fun clearPinnedPeers() {
        val existing = withTimeout(15_000) { repo.settings.first().pinnedPeers }
        for (key in existing) {
            repo.togglePinnedPeer(key)
        }
        withTimeout(15_000) { repo.settings.first { it.pinnedPeers.isEmpty() } }
    }

    @Test
    fun `togglePinnedPeer adds, removes, trims keys, ignores blanks, and persists across instances`() =
        runBlocking {
            clearPinnedPeers()
            try {
                repo.togglePinnedPeer("   ")
                val afterBlank = withTimeout(15_000) { repo.settings.first() }
                assertTrue(afterBlank.pinnedPeers.isEmpty())

                repo.togglePinnedPeer("  mesh|host|home-nas  ")
                val afterAdd =
                    withTimeout(15_000) { repo.settings.first { "mesh|host|home-nas" in it.pinnedPeers } }
                assertEquals(setOf("mesh|host|home-nas"), afterAdd.pinnedPeers)

                repo.togglePinnedPeer("mesh|ip|10.126.126.9")
                val afterSecondAdd =
                    withTimeout(15_000) { repo.settings.first { it.pinnedPeers.size == 2 } }
                assertEquals(setOf("mesh|host|home-nas", "mesh|ip|10.126.126.9"), afterSecondAdd.pinnedPeers)

                // Fresh repository instance reads the same persisted pinned peers from DataStore.
                val freshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val freshRepo = SettingsRepository(ApplicationProvider.getApplicationContext(), scope = freshScope)
                try {
                    val reloaded = withTimeout(15_000) { freshRepo.settings.first { it.pinnedPeers.size == 2 } }
                    assertEquals(setOf("mesh|host|home-nas", "mesh|ip|10.126.126.9"), reloaded.pinnedPeers)
                } finally {
                    freshScope.coroutineContext[Job]?.cancelAndJoin()
                }

                // Toggling an existing key removes only that key.
                repo.togglePinnedPeer("mesh|host|home-nas")
                val afterRemove =
                    withTimeout(15_000) { repo.settings.first { "mesh|host|home-nas" !in it.pinnedPeers } }
                assertEquals(setOf("mesh|ip|10.126.126.9"), afterRemove.pinnedPeers)
            } finally {
                clearPinnedPeers()
            }
            Unit
        }

    @Test
    fun `togglePinnedPeer removes legacy display-name key on unpin and upgrades to stable ID key on re-pin`() =
        runBlocking {
            clearPinnedPeers()
            try {
                val canonicalKey = "net-uuid-1|host|home-nas"
                val legacyKey = "Home|host|home-nas"

                // Seed pre-upgrade legacy display-name pin key.
                repo.togglePinnedPeer(legacyKey)
                withTimeout(15_000) { repo.settings.first { legacyKey in it.pinnedPeers } }

                // Unpinning via canonical + legacy key removes the legacy entry cleanly.
                repo.togglePinnedPeer(canonicalKey, legacyPeerKey = legacyKey)
                val afterUnpin =
                    withTimeout(15_000) { repo.settings.first { it.pinnedPeers.isEmpty() } }
                assertTrue(afterUnpin.pinnedPeers.isEmpty())

                // Re-pinning (e.g. via Undo) writes only the canonical stable-ID key.
                repo.togglePinnedPeer(canonicalKey, legacyPeerKey = legacyKey)
                val afterRepin =
                    withTimeout(15_000) { repo.settings.first { canonicalKey in it.pinnedPeers } }
                assertEquals(setOf(canonicalKey), afterRepin.pinnedPeers)

                // If both legacy and canonical keys coexist, a single toggle removes both.
                repo.togglePinnedPeer(legacyKey)
                withTimeout(15_000) { repo.settings.first { it.pinnedPeers.size == 2 } }
                repo.togglePinnedPeer(canonicalKey, legacyPeerKey = legacyKey)
                val afterCleanBoth =
                    withTimeout(15_000) { repo.settings.first { it.pinnedPeers.isEmpty() } }
                assertTrue(afterCleanBoth.pinnedPeers.isEmpty())
            } finally {
                clearPinnedPeers()
            }
            Unit
        }

    @Test
    fun `networksSortMode defaults to Created, persists changes across instances, and falls back for unknown values`() =
        runBlocking {
            assertEquals(NetworkSortMode.Created, NetworkSortMode.fromWireValue(null))
            assertEquals(NetworkSortMode.Created, NetworkSortMode.fromWireValue("unknown_mode"))
            assertEquals(NetworkSortMode.ActiveFirst, NetworkSortMode.fromWireValue("active_first"))
            assertEquals(NetworkSortMode.Custom, NetworkSortMode.fromWireValue("custom"))

            repo.setNetworksSortMode(NetworkSortMode.Created)
            withTimeout(15_000) { repo.settings.first { it.networksSortMode == NetworkSortMode.Created } }
            try {
                repo.setNetworksSortMode(NetworkSortMode.ActiveFirst)
                val activeFirst =
                    withTimeout(15_000) {
                        repo.settings.first { it.networksSortMode == NetworkSortMode.ActiveFirst }
                    }
                assertEquals(NetworkSortMode.ActiveFirst, activeFirst.networksSortMode)

                // Fresh repository instance reads the same persisted sort mode from DataStore.
                val freshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val freshRepo = SettingsRepository(ApplicationProvider.getApplicationContext(), scope = freshScope)
                try {
                    val reloaded =
                        withTimeout(15_000) {
                            freshRepo.settings.first { it.networksSortMode == NetworkSortMode.ActiveFirst }
                        }
                    assertEquals(NetworkSortMode.ActiveFirst, reloaded.networksSortMode)
                } finally {
                    freshScope.coroutineContext[Job]?.cancelAndJoin()
                }

                repo.setNetworksSortMode(NetworkSortMode.RecentlyUsed)
                val recentlyUsed =
                    withTimeout(15_000) {
                        repo.settings.first { it.networksSortMode == NetworkSortMode.RecentlyUsed }
                    }
                assertEquals(NetworkSortMode.RecentlyUsed, recentlyUsed.networksSortMode)

                repo.setNetworksSortMode(NetworkSortMode.Custom)
                val custom =
                    withTimeout(15_000) {
                        repo.settings.first { it.networksSortMode == NetworkSortMode.Custom }
                    }
                assertEquals(NetworkSortMode.Custom, custom.networksSortMode)
            } finally {
                repo.setNetworksSortMode(NetworkSortMode.Created)
                withTimeout(15_000) { repo.settings.first { it.networksSortMode == NetworkSortMode.Created } }
            }
            Unit
        }

    @Test
    fun `auto tunnel settings persist and normalize trusted wifi ssids`() =
        runBlocking {
            try {
                repo.setAutoTunnelEnabled(true)
                repo.addTrustedWifiSsid("  \"Home_Fiber_5G\"  ")
                repo.addTrustedWifiSsid("<unknown ssid>")
                repo.setAutoTunnelUseWildcards(true)
                repo.setAutoTunnelOnUntrustedWifi(false)
                repo.setAutoTunnelOnMobileData(false)
                repo.setAutoTunnelOnEthernet(true)
                repo.setAutoTunnelStopOnNoInternet(false)
                repo.setAutoTunnelPauseOnCaptivePortal(false)
                repo.setAutoTunnelWifiStopDelaySec(15)
                repo.setAutoTunnelTileAdded(true)

                val updated =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.autoTunnelEnabled &&
                                it.trustedWifiSsids == setOf("Home_Fiber_5G") &&
                                it.autoTunnelUseWildcards &&
                                !it.autoTunnelOnUntrustedWifi &&
                                !it.autoTunnelOnMobileData &&
                                it.autoTunnelOnEthernet &&
                                !it.autoTunnelStopOnNoInternet &&
                                !it.autoTunnelPauseOnCaptivePortal &&
                                it.autoTunnelWifiStopDelaySec == 15 &&
                                it.autoTunnelTileAdded
                        }
                    }
                assertEquals(setOf("Home_Fiber_5G"), updated.trustedWifiSsids)
                assertTrue(updated.autoTunnelUseWildcards)

                repo.removeTrustedWifiSsid("Home_Fiber_5G")
                val afterRemove = withTimeout(15_000) { repo.settings.first { it.trustedWifiSsids.isEmpty() } }
                assertTrue(afterRemove.trustedWifiSsids.isEmpty())
            } finally {
                repo.setAutoTunnelEnabled(false)
                repo.removeTrustedWifiSsid("Home_Fiber_5G")
                repo.setAutoTunnelUseWildcards(false)
                repo.setAutoTunnelOnUntrustedWifi(true)
                repo.setAutoTunnelOnMobileData(true)
                repo.setAutoTunnelOnEthernet(false)
                repo.setAutoTunnelStopOnNoInternet(true)
                repo.setAutoTunnelPauseOnCaptivePortal(true)
                repo.setAutoTunnelWifiStopDelaySec(5)
                repo.setAutoTunnelTileAdded(false)
                withTimeout(15_000) {
                    repo.settings.first {
                        !it.autoTunnelEnabled &&
                            it.trustedWifiSsids.isEmpty() &&
                            !it.autoTunnelUseWildcards &&
                            it.autoTunnelOnUntrustedWifi &&
                            it.autoTunnelOnMobileData &&
                            !it.autoTunnelOnEthernet &&
                            it.autoTunnelStopOnNoInternet &&
                            it.autoTunnelPauseOnCaptivePortal &&
                            it.autoTunnelWifiStopDelaySec == 5 &&
                            !it.autoTunnelTileAdded
                    }
                }
            }
            Unit
        }

    @Test
    fun `customHosts reuses cached parsed list on unrelated preference writes and updates when hosts change`() =
        runBlocking {
            val initialHosts = listOf("192.168.1.10 nas.local", "::1 ipv6.local")
            val updatedHosts = listOf("10.0.0.1 router.local")
            try {
                repo.setCustomHosts(initialHosts)
                val afterSet = withTimeout(15_000) { repo.settings.first { it.customHosts == initialHosts } }
                assertEquals(initialHosts, afterSet.customHosts)

                // Unrelated preference edit should reuse the exact cached List<String> instance.
                repo.setAllowLanAccess(true)
                val afterUnrelatedWrite = withTimeout(15_000) { repo.settings.first { it.allowLanAccess } }
                assertSame(afterSet.customHosts, afterUnrelatedWrite.customHosts)

                // Updating customHosts should parse and emit a new list instance.
                repo.setCustomHosts(updatedHosts)
                val afterHostsUpdate = withTimeout(15_000) { repo.settings.first { it.customHosts == updatedHosts } }
                assertNotSame(afterUnrelatedWrite.customHosts, afterHostsUpdate.customHosts)
                assertEquals(updatedHosts, afterHostsUpdate.customHosts)
            } finally {
                repo.setAllowLanAccess(false)
                repo.setCustomHosts(emptyList())
                withTimeout(15_000) { repo.settings.first { !it.allowLanAccess && it.customHosts.isEmpty() } }
            }
            Unit
        }

    @Test
    fun `updateCheckEtag cache persists and clears in DataStore`() =
        runBlocking {
            repo.clearUpdateCheckEtagCache()
            val clearedInitial =
                withTimeout(15_000) {
                    repo.settings.first { it.updateCheckEtag.isEmpty() && it.updateCheckCachedVersion.isEmpty() }
                }
            assertEquals("", clearedInitial.updateCheckEtag)
            assertEquals("", clearedInitial.updateCheckCachedVersion)

            try {
                repo.saveUpdateCheckEtagCache(etag = " W/\"abc123\" ", cachedVersion = " 0.3.0 ")
                val saved =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.updateCheckEtag == "W/\"abc123\"" && it.updateCheckCachedVersion == "0.3.0"
                        }
                    }
                assertEquals("W/\"abc123\"", saved.updateCheckEtag)
                assertEquals("0.3.0", saved.updateCheckCachedVersion)

                repo.clearUpdateCheckEtagCache()
                val cleared =
                    withTimeout(15_000) {
                        repo.settings.first { it.updateCheckEtag.isEmpty() && it.updateCheckCachedVersion.isEmpty() }
                    }
                assertEquals("", cleared.updateCheckEtag)
                assertEquals("", cleared.updateCheckCachedVersion)
            } finally {
                repo.clearUpdateCheckEtagCache()
            }
            Unit
        }

    @Test
    fun `auto tunnel transport targets and ssid mappings persist, normalize, and resolve conflicts atomically`() =
        runBlocking {
            try {
                repo.setAutoTunnelUntrustedWifiNetworkId("net-wifi")
                repo.setAutoTunnelMobileDataNetworkId("net-mobile")
                repo.setAutoTunnelEthernetNetworkId("net-eth")
                repo.addTrustedWifiSsid("Office_5G")
                withTimeout(15_000) {
                    repo.settings.first {
                        it.autoTunnelUntrustedWifiNetworkId == "net-wifi" &&
                            it.autoTunnelMobileDataNetworkId == "net-mobile" &&
                            it.autoTunnelEthernetNetworkId == "net-eth" &&
                            "Office_5G" in it.trustedWifiSsids
                    }
                }

                // Mapping an SSID normalizes it and atomically removes it from trustedWifiSsids.
                repo.setWifiSsidNetworkMapping("  \"Office_5G\"  ", "net-office")
                repo.setWifiSsidNetworkMapping("<unknown ssid>", "net-ignored")
                val afterMap =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.wifiSsidNetworkMappings == mapOf("Office_5G" to "net-office") &&
                                "Office_5G" !in it.trustedWifiSsids
                        }
                    }
                assertEquals(mapOf("Office_5G" to "net-office"), afterMap.wifiSsidNetworkMappings)
                assertFalse("Office_5G" in afterMap.trustedWifiSsids)

                // Trusting a mapped SSID atomically removes it from wifiSsidNetworkMappings.
                repo.addTrustedWifiSsid("\"Office_5G\"")
                val afterTrust =
                    withTimeout(15_000) {
                        repo.settings.first {
                            "Office_5G" in it.trustedWifiSsids &&
                                "Office_5G" !in it.wifiSsidNetworkMappings
                        }
                    }
                assertTrue("Office_5G" in afterTrust.trustedWifiSsids)
                assertTrue(afterTrust.wifiSsidNetworkMappings.isEmpty())

                // Re-mapping and removing works cleanly, and wildcard trusted rules stay intact while exact matches are removed.
                repo.addTrustedWifiSsid("Office-*")
                repo.addTrustedWifiSsid("Office-Guest")
                withTimeout(15_000) {
                    repo.settings.first {
                        "Office-*" in it.trustedWifiSsids &&
                            "Office-Guest" in it.trustedWifiSsids
                    }
                }
                repo.setWifiSsidNetworkMapping("Office-Guest", "net-work")
                val afterWildcardMap =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.wifiSsidNetworkMappings["Office-Guest"] == "net-work" &&
                                "Office-Guest" !in it.trustedWifiSsids
                        }
                    }
                assertTrue("Office-*" in afterWildcardMap.trustedWifiSsids)
                assertFalse("Office-Guest" in afterWildcardMap.trustedWifiSsids)
                repo.removeWifiSsidNetworkMapping("Office-Guest")
                repo.removeTrustedWifiSsid("Office-*")

                repo.setWifiSsidNetworkMapping("Lab_WiFi", "net-lab")
                withTimeout(15_000) { repo.settings.first { it.wifiSsidNetworkMappings["Lab_WiFi"] == "net-lab" } }
                repo.removeWifiSsidNetworkMapping("Lab_WiFi")
                val afterRemove =
                    withTimeout(15_000) { repo.settings.first { it.wifiSsidNetworkMappings.isEmpty() } }
                assertTrue(afterRemove.wifiSsidNetworkMappings.isEmpty())
            } finally {
                repo.setAutoTunnelUntrustedWifiNetworkId(null)
                repo.setAutoTunnelMobileDataNetworkId(null)
                repo.setAutoTunnelEthernetNetworkId(null)
                repo.removeTrustedWifiSsid("Office_5G")
                repo.removeTrustedWifiSsid("Office-*")
                repo.removeTrustedWifiSsid("Office-Guest")
                repo.removeWifiSsidNetworkMapping("Office_5G")
                repo.removeWifiSsidNetworkMapping("Office-Guest")
                repo.removeWifiSsidNetworkMapping("Lab_WiFi")
                withTimeout(15_000) {
                    repo.settings.first {
                        it.autoTunnelUntrustedWifiNetworkId == null &&
                            it.autoTunnelMobileDataNetworkId == null &&
                            it.autoTunnelEthernetNetworkId == null &&
                            it.trustedWifiSsids.isEmpty() &&
                            it.wifiSsidNetworkMappings.isEmpty()
                    }
                }
            }
            Unit
        }

    @Test
    fun `getCurrentSettings matches settings flow on security fields and updates boot cache`() =
        runBlocking {
            try {
                repo.setAppLockEnabled(true)
                repo.setAppLockTimeoutSec(AppLockTimeout.FIVE_MIN_SEC)
                repo.setLockQuickControls(true)
                repo.setScreenProtectionEnabled(true)

                val streamed =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.appLockEnabled &&
                                it.appLockTimeoutSec == AppLockTimeout.FIVE_MIN_SEC &&
                                it.lockQuickControls &&
                                it.screenProtectionEnabled
                        }
                    }
                val current = repo.getCurrentSettings()

                assertTrue(current.appLockEnabled)
                assertEquals(AppLockTimeout.FIVE_MIN_SEC, current.appLockTimeoutSec)
                assertTrue(current.lockQuickControls)
                assertTrue(current.screenProtectionEnabled)
                assertEquals(streamed, current)

                val bootPrefs =
                    ApplicationProvider
                        .getApplicationContext<Context>()
                        .getSharedPreferences(SettingsRepository.BOOT_PREFS_NAME, Context.MODE_PRIVATE)
                assertTrue(bootPrefs.getBoolean(SettingsRepository.BOOT_APP_LOCK_ENABLED_KEY, false))
                assertTrue(bootPrefs.getBoolean(SettingsRepository.BOOT_SCREEN_PROTECTION_KEY, false))
            } finally {
                repo.setAppLockEnabled(false)
                repo.setAppLockTimeoutSec(AppLockTimeout.DEFAULT_SEC)
                repo.setLockQuickControls(false)
                repo.setScreenProtectionEnabled(false)
                withTimeout(15_000) {
                    repo.settings.first {
                        !it.appLockEnabled &&
                            it.appLockTimeoutSec == AppLockTimeout.DEFAULT_SEC &&
                            !it.lockQuickControls &&
                            !it.screenProtectionEnabled
                    }
                }
            }
            Unit
        }

    @Test
    fun `pending update clears via clearPendingUpdate and recordUpdateCheck`() =
        runBlocking {
            val release =
                ReleaseInfo(
                    version = "1.2.3",
                    url = "https://github.com/xihale/easytier-android/releases/tag/v1.2.3",
                    notes = "Bug fixes",
                    apkUrl = "https://example.com/app-v1.2.3.apk",
                    apkSize = 12_345_678L,
                    apkSha256 = "abcdef0123456789",
                    apkChecksumUrl = "https://example.com/app-v1.2.3.apk.sha256",
                )
            try {
                repo.recordUpdateCheck(checkedAt = 1_700_000_000_000L, pendingUpdate = release)
                val recorded =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.lastUpdateCheckAt == 1_700_000_000_000L &&
                                it.pendingUpdateVersion == release.version
                        }
                    }
                assertEquals(recorded, repo.getCurrentSettings())
                assertEquals(release.url, recorded.pendingUpdateUrl)
                assertEquals(release.notes, recorded.pendingUpdateNotes)
                assertEquals(release.apkUrl, recorded.pendingUpdateApkUrl)
                assertEquals(release.apkSize, recorded.pendingUpdateApkSize)
                assertEquals(release.apkSha256, recorded.pendingUpdateApkSha256)
                assertEquals(release.apkChecksumUrl, recorded.pendingUpdateApkChecksumUrl)

                repo.clearPendingUpdate()
                val afterClear =
                    withTimeout(15_000) {
                        repo.settings.first { it.pendingUpdateVersion.isEmpty() }
                    }
                assertEquals(1_700_000_000_000L, afterClear.lastUpdateCheckAt)
                assertEquals("", afterClear.pendingUpdateUrl)
                assertEquals("", afterClear.pendingUpdateNotes)
                assertEquals("", afterClear.pendingUpdateApkUrl)
                assertEquals(0L, afterClear.pendingUpdateApkSize)
                assertEquals("", afterClear.pendingUpdateApkSha256)
                assertEquals("", afterClear.pendingUpdateApkChecksumUrl)
                assertEquals(afterClear, repo.getCurrentSettings())

                repo.recordUpdateCheck(checkedAt = 1_700_000_050_000L, pendingUpdate = release)
                withTimeout(15_000) { repo.settings.first { it.pendingUpdateVersion == release.version } }

                repo.recordUpdateCheck(checkedAt = 1_700_000_100_000L, clearPending = true)
                val afterRecordClear =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.lastUpdateCheckAt == 1_700_000_100_000L &&
                                it.pendingUpdateVersion.isEmpty()
                        }
                    }
                assertEquals("", afterRecordClear.pendingUpdateUrl)
                assertEquals("", afterRecordClear.pendingUpdateNotes)
                assertEquals("", afterRecordClear.pendingUpdateApkUrl)
                assertEquals(0L, afterRecordClear.pendingUpdateApkSize)
                assertEquals("", afterRecordClear.pendingUpdateApkSha256)
                assertEquals("", afterRecordClear.pendingUpdateApkChecksumUrl)
                assertEquals(afterRecordClear, repo.getCurrentSettings())
            } finally {
                repo.recordUpdateCheck(checkedAt = 0L, clearPending = true)
                withTimeout(15_000) {
                    repo.settings.first { it.lastUpdateCheckAt == 0L && it.pendingUpdateVersion.isEmpty() }
                }
            }
            Unit
        }

    @Test
    fun `nullable target network IDs normalize whitespace and clear on null or blank`() =
        runBlocking {
            try {
                repo.setAutoTunnelUntrustedWifiNetworkId("  net-wifi  ")
                repo.setAutoTunnelMobileDataNetworkId("  net-mobile  ")
                repo.setAutoTunnelEthernetNetworkId("  net-eth  ")

                val populated =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.autoTunnelUntrustedWifiNetworkId == "net-wifi" &&
                                it.autoTunnelMobileDataNetworkId == "net-mobile" &&
                                it.autoTunnelEthernetNetworkId == "net-eth"
                        }
                    }
                assertEquals(populated, repo.getCurrentSettings())

                repo.setAutoTunnelUntrustedWifiNetworkId(null)
                repo.setAutoTunnelMobileDataNetworkId("   ")
                repo.setAutoTunnelEthernetNetworkId("")

                val cleared =
                    withTimeout(15_000) {
                        repo.settings.first {
                            it.autoTunnelUntrustedWifiNetworkId == null &&
                                it.autoTunnelMobileDataNetworkId == null &&
                                it.autoTunnelEthernetNetworkId == null
                        }
                    }
                assertNull(cleared.autoTunnelUntrustedWifiNetworkId)
                assertNull(cleared.autoTunnelMobileDataNetworkId)
                assertNull(cleared.autoTunnelEthernetNetworkId)
                assertEquals(cleared, repo.getCurrentSettings())
            } finally {
                repo.setAutoTunnelUntrustedWifiNetworkId(null)
                repo.setAutoTunnelMobileDataNetworkId(null)
                repo.setAutoTunnelEthernetNetworkId(null)
                withTimeout(15_000) {
                    repo.settings.first {
                        it.autoTunnelUntrustedWifiNetworkId == null &&
                            it.autoTunnelMobileDataNetworkId == null &&
                            it.autoTunnelEthernetNetworkId == null
                    }
                }
            }
            Unit
        }
}
