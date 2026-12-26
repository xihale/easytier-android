package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksSource
import com.easytier.android.data.store.SettingsSource
import com.easytier.android.data.store.SplitTunnelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VpnControllerSplitTunnelTest {
    private class FakeSettingsSource(
        initial: AppSettings,
    ) : SettingsSource {
        val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state

        override suspend fun setServiceDesiredRunning(running: Boolean) {
            state.value = state.value.copy(serviceDesiredRunning = running)
        }
    }

    private class FakeNetworksSource(
        initial: List<SavedNetwork> = emptyList(),
    ) : NetworksSource {
        val state = MutableStateFlow(initial)
        override val networks: Flow<List<SavedNetwork>> = state
    }

    private class FakeConnectivityMonitor : ConnectivityMonitorPort {
        private val _hasPhysicalNetwork = MutableStateFlow(true)
        override val hasPhysicalNetwork: StateFlow<Boolean> = _hasPhysicalNetwork.asStateFlow()

        override fun querySnapshot() = NetworkConnectivityMonitor.ConnectivitySnapshot(true, true)

        override fun start() = Unit

        override fun stop() = Unit

        override fun triggerDiscoveryBurst() = Unit

        override fun cancelDiscoveryBurst() = Unit
    }

    private class FakeScreenSleepMonitor : ScreenSleepMonitorPort {
        override var isStarted: Boolean = false
        override val screenInteractive: Boolean = true

        override fun currentSnapshot() =
            ScreenSleepSnapshot(
                screenInteractive = true,
                isCharging = false,
                isWirelessDebugging = false,
            )

        override fun refresh() = currentSnapshot()

        override fun start() {
            isStarted = true
        }

        override fun stop() {
            isStarted = false
        }
    }

    private class RecordingPlatformBridge : VpnPlatformBridge {
        val tunSpecs = CopyOnWriteArrayList<TunSpec>()
        val elapsedMs = AtomicLong(1_000L)

        override fun prepareVpn(): Intent? = null

        override fun startVpnTun(spec: TunSpec) {
            tunSpecs.add(spec)
        }

        override fun stopVpnTun() = Unit

        override fun startForegroundService(text: String) = Unit

        override fun stopForegroundService() = Unit

        override fun showToast(message: String) = Unit

        override fun getString(
            resId: Int,
            vararg formatArgs: Any,
        ): String = "res:$resId"

        override fun currentElapsedRealtimeMs(): Long = elapsedMs.get()

        override fun currentTimeMillis(): Long = 1_700_000_000_000L

        override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = Unit

        override fun cancelIdleSleepAlarm() = Unit

        override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = Unit

        override fun cancelBoundaryAlarm() = Unit

        override fun logD(
            tag: String,
            msg: String,
        ) = Unit

        override fun logI(
            tag: String,
            msg: String,
        ) = Unit

        override fun logW(
            tag: String,
            msg: String,
        ) = Unit

        override fun logE(
            tag: String,
            msg: String,
            throwable: Throwable?,
        ) = Unit
    }

    private class RunningInfoNativeBridge(
        private vararg val instanceNames: String,
        private val routesJson: String = "[]",
    ) : NativeEngineBridge {
        val runCalls = AtomicInteger(0)
        val retainCalls = AtomicInteger(0)

        // 10.144.144.2 = (10<<24)|(144<<16)|(144<<8)|2 = 177246210
        private val runningJson: String =
            buildString {
                append("""{"map":{""")
                instanceNames.forEachIndexed { idx, name ->
                    if (idx > 0) append(',')
                    val addr = 177246210 + idx
                    append(
                        """
                        "$name": {
                          "running": true,
                          "my_node_info": {
                            "virtual_ipv4": {
                              "address": { "addr": $addr },
                              "network_length": 24
                            }
                          },
                          "routes": $routesJson,
                          "peers": []
                        }
                        """.trimIndent(),
                    )
                }
                append("}}")
            }

        override fun runNetworkInstance(config: String): Int {
            runCalls.incrementAndGet()
            return 0
        }

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
            retainCalls.incrementAndGet()
            return 0
        }

        override fun collectNetworkInfos(maxLength: Int): String = runningJson

        override fun getLastError(): String = ""
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    @Test
    fun `split tunnel changes hot-reconcile TUN without restarting Rust core instances`() =
        runBlocking {
            val selfPkg = "com.easytier.android.native"
            val net =
                SavedNetwork(
                    id = "mesh",
                    config =
                        NetworkConfig(
                            networkName = "mesh",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                )
            val nativeBridge = RunningInfoNativeBridge("mesh")
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        splitTunnelMode = SplitTunnelMode.Off,
                        splitTunnelApps = emptySet(),
                        idleSleepMinutes = 0,
                    ),
                )
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = FakeNetworksSource(listOf(net)),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 30L,
                    selfPackageName = selfPkg,
                )
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(net)).isSuccess)
                awaitCondition { platform.tunSpecs.isNotEmpty() }

                val initialSpec = platform.tunSpecs.last()
                assertEquals(SplitTunnelMode.Off, initialSpec.splitTunnelMode)
                assertEquals(emptyList<String>(), initialSpec.splitTunnelApps)

                // Reset engine counters to verify zero Rust restarts during split-tunnel changes
                nativeBridge.runCalls.set(0)
                nativeBridge.retainCalls.set(0)
                val countAfterInitial = platform.tunSpecs.size

                // Rapidly toggle Exclude apps within debounce window -> coalesced into single TUN update
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        splitTunnelMode = SplitTunnelMode.Exclude,
                        splitTunnelApps = setOf("com.bank.app"),
                    )
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        splitTunnelMode = SplitTunnelMode.Exclude,
                        splitTunnelApps = setOf("com.bank.app", "com.media.app", selfPkg),
                    )

                awaitCondition {
                    platform.tunSpecs.lastOrNull()?.splitTunnelMode == SplitTunnelMode.Exclude
                }
                delay(80L)

                val excludeSpec = platform.tunSpecs.last()
                assertEquals(SplitTunnelMode.Exclude, excludeSpec.splitTunnelMode)
                assertEquals(listOf("com.bank.app", "com.media.app"), excludeSpec.splitTunnelApps)
                assertEquals(countAfterInitial + 1, platform.tunSpecs.size)
                assertEquals("Rust core must not be restarted", 0, nativeBridge.runCalls.get())
                assertEquals("Rust core must not be retained/stopped", 0, nativeBridge.retainCalls.get())

                // Switch to Include mode with two apps
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        splitTunnelMode = SplitTunnelMode.Include,
                        splitTunnelApps = setOf("org.mozilla.firefox", "com.rdp.client", selfPkg),
                    )
                awaitCondition {
                    platform.tunSpecs.lastOrNull()?.splitTunnelMode == SplitTunnelMode.Include
                }
                val includeSpec = platform.tunSpecs.last()
                assertEquals(listOf("com.rdp.client", "org.mozilla.firefox"), includeSpec.splitTunnelApps)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())

                // Clearing apps in Include mode falls back to Off safely
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        splitTunnelMode = SplitTunnelMode.Include,
                        splitTunnelApps = emptySet(),
                    )
                awaitCondition {
                    platform.tunSpecs.lastOrNull()?.splitTunnelMode == SplitTunnelMode.Off
                }
                assertEquals(emptyList<String>(), platform.tunSpecs.last().splitTunnelApps)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `allowLanAccess toggle hot-rebuilds TUN routes without restarting Rust core instances`() =
        runBlocking {
            // 10.144.144.5 = (10<<24)|(144<<16)|(144<<8)|5 = 177246213
            val exitRouteJson =
                """
                [
                  {
                    "peer_id": 2,
                    "ipv4_addr": {
                      "address": { "addr": 177246213 },
                      "network_length": 24
                    },
                    "proxy_cidrs": ["0.0.0.0/0", "192.168.50.0/24"]
                  }
                ]
                """.trimIndent()
            val net =
                SavedNetwork(
                    id = "mesh",
                    config =
                        NetworkConfig(
                            networkName = "mesh",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                            exitNodes = listOf("10.144.144.5"),
                        ),
                    enabled = true,
                )
            val nativeBridge = RunningInfoNativeBridge("mesh", routesJson = exitRouteJson)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        allowLanAccess = false,
                        idleSleepMinutes = 0,
                    ),
                )
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = FakeNetworksSource(listOf(net)),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 30L,
                    selfPackageName = "com.easytier.android.native",
                )
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(net)).isSuccess)
                awaitCondition { platform.tunSpecs.isNotEmpty() }

                val initialSpec = platform.tunSpecs.last()
                assertTrue("0.0.0.0/0" in initialSpec.routes.map { it.format() })

                nativeBridge.runCalls.set(0)
                nativeBridge.retainCalls.set(0)
                val countBeforeToggle = platform.tunSpecs.size

                // Enable Allow LAN access -> hot-rebuilds TUN with subtracted CIDRs, zero Rust restarts
                settingsSource.state.value = settingsSource.state.value.copy(allowLanAccess = true)
                awaitCondition {
                    platform.tunSpecs.size > countBeforeToggle &&
                        platform.tunSpecs
                            .last()
                            .routes
                            .none { it.format() == "0.0.0.0/0" }
                }
                val lanRoutes =
                    platform.tunSpecs
                        .last()
                        .routes
                        .map { it.format() }
                assertFalse("0.0.0.0/0" in lanRoutes)
                assertTrue("10.144.144.0/24" in lanRoutes)
                assertTrue("192.168.50.0/24" in lanRoutes)
                assertTrue("1.0.0.0/8" in lanRoutes)
                assertEquals("Rust core must not restart on allowLanAccess toggle", 0, nativeBridge.runCalls.get())
                assertEquals("Rust core must not stop on allowLanAccess toggle", 0, nativeBridge.retainCalls.get())

                // Disable Allow LAN access -> restores full 0.0.0.0/0 route without Rust restarts
                val countAfterEnable = platform.tunSpecs.size
                settingsSource.state.value = settingsSource.state.value.copy(allowLanAccess = false)
                awaitCondition {
                    platform.tunSpecs.size > countAfterEnable &&
                        platform.tunSpecs
                            .last()
                            .routes
                            .any { it.format() == "0.0.0.0/0" }
                }
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `per-network split tunnel override defers on save-only and hot-rebuilds on explicit apply without engine restart`() =
        runBlocking {
            val selfPkg = "com.easytier.android.native"
            val workNet =
                SavedNetwork(
                    id = "work-id",
                    config =
                        NetworkConfig(
                            networkName = "work",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                    splitTunnelOverride =
                        SplitTunnelOverride(
                            mode = SplitTunnelMode.Include,
                            apps = setOf("com.slack", "com.github.android", selfPkg),
                        ),
                )
            val nativeBridge = RunningInfoNativeBridge("work-id")
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        splitTunnelMode = SplitTunnelMode.Exclude,
                        splitTunnelApps = setOf("com.global.bypass"),
                        idleSleepMinutes = 0,
                    ),
                )
            val networksSource = FakeNetworksSource(listOf(workNet))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 30L,
                    selfPackageName = selfPkg,
                )
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(workNet)).isSuccess)
                awaitCondition { platform.tunSpecs.isNotEmpty() }

                val initialSpec = platform.tunSpecs.last()
                assertEquals("work-id", initialSpec.instanceName)
                assertEquals("work", initialSpec.displayName)
                assertEquals(SplitTunnelMode.Include, initialSpec.splitTunnelMode)
                assertEquals(listOf("com.github.android", "com.slack"), initialSpec.splitTunnelApps)

                nativeBridge.runCalls.set(0)
                nativeBridge.retainCalls.set(0)
                val countBeforeGlobalChange = platform.tunSpecs.size

                // Global AppSettings change must NOT rebuild TUN for a network with an explicit override
                settingsSource.state.value =
                    settingsSource.state.value.copy(
                        splitTunnelMode = SplitTunnelMode.Exclude,
                        splitTunnelApps = setOf("com.other.global"),
                    )
                delay(100L)
                assertEquals(countBeforeGlobalChange, platform.tunSpecs.size)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())

                // Save-only write (DataStore emission without explicit apply) must NOT reconcile live TUN
                val updatedWork =
                    workNet.copy(
                        splitTunnelOverride =
                            SplitTunnelOverride(
                                mode = SplitTunnelMode.Exclude,
                                apps = setOf("com.media.app", selfPkg),
                            ),
                    )
                networksSource.state.value = listOf(updatedWork)
                delay(100L)
                assertEquals(
                    "Save-only splitTunnelOverride write must not reconcile live TUN",
                    countBeforeGlobalChange,
                    platform.tunSpecs.size,
                )
                assertEquals(SplitTunnelMode.Include, platform.tunSpecs.last().splitTunnelMode)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())

                // Explicit Save & apply (startEnabled = true -> onEnabledChanged) hot-rebuilds TUN without restarting engine
                controller.onEnabledChanged(updatedWork, enabled = true)
                awaitCondition {
                    platform.tunSpecs.lastOrNull()?.splitTunnelMode == SplitTunnelMode.Exclude
                }
                val excludeSpec = platform.tunSpecs.last()
                assertEquals(listOf("com.media.app"), excludeSpec.splitTunnelApps)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())

                // Reverting override to null on Save-only stays deferred until explicit apply
                val countBeforeRevert = platform.tunSpecs.size
                val revertedWork = workNet.copy(splitTunnelOverride = null)
                networksSource.state.value = listOf(revertedWork)
                delay(100L)
                assertEquals(countBeforeRevert, platform.tunSpecs.size)

                controller.onEnabledChanged(revertedWork, enabled = true)
                awaitCondition {
                    platform.tunSpecs.lastOrNull()?.splitTunnelApps == listOf("com.other.global")
                }
                assertEquals(SplitTunnelMode.Exclude, platform.tunSpecs.last().splitTunnelMode)
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `switching between two networks with different split-tunnel policies hot-swaps TUN`() =
        runBlocking {
            val selfPkg = "com.easytier.android.native"
            val workNet =
                SavedNetwork(
                    id = "work-id",
                    config =
                        NetworkConfig(
                            networkName = "work",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                    splitTunnelOverride =
                        SplitTunnelOverride(
                            mode = SplitTunnelMode.Include,
                            apps = setOf("com.slack"),
                        ),
                )
            val homeNet =
                SavedNetwork(
                    id = "home-id",
                    config =
                        NetworkConfig(
                            networkName = "home",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11020"),
                        ),
                    enabled = true,
                    splitTunnelOverride = null, // inherits global Exclude
                )
            val nativeBridge = RunningInfoNativeBridge("work-id", "home-id")
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val settingsSource =
                FakeSettingsSource(
                    AppSettings(
                        enableVpn = true,
                        splitTunnelMode = SplitTunnelMode.Exclude,
                        splitTunnelApps = setOf("com.bank.app"),
                        idleSleepMinutes = 0,
                    ),
                )
            val networksSource = FakeNetworksSource(listOf(workNet, homeNet))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    globalNetReloadDebounceMs = 30L,
                    selfPackageName = selfPkg,
                )
            try {
                // Start both networks; Work VPN and Home Lab plan distinct TunSpecs
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(workNet, homeNet)).isSuccess)
                awaitCondition {
                    platform.tunSpecs.any { it.instanceName == "work-id" } &&
                        platform.tunSpecs.any { it.instanceName == "home-id" }
                }

                val workSpec = platform.tunSpecs.last { it.instanceName == "work-id" }
                val homeSpec = platform.tunSpecs.last { it.instanceName == "home-id" }
                assertEquals("work", workSpec.displayName)
                assertEquals("home", homeSpec.displayName)
                assertEquals(SplitTunnelMode.Include, workSpec.splitTunnelMode)
                assertEquals(listOf("com.slack"), workSpec.splitTunnelApps)
                assertEquals(SplitTunnelMode.Exclude, homeSpec.splitTunnelMode)
                assertEquals(listOf("com.bank.app"), homeSpec.splitTunnelApps)

                // Disable active TUN owner -> remaining network reclaims TUN with its policy without restarting
                val lastOwner = platform.tunSpecs.last().instanceName
                val toStop = if (lastOwner == "work-id") workNet else homeNet
                val remainingId = if (lastOwner == "work-id") "home-id" else "work-id"
                val remainingDisplayName = if (lastOwner == "work-id") "home" else "work"
                val expectedMode = if (remainingId == "home-id") SplitTunnelMode.Exclude else SplitTunnelMode.Include
                val countBeforeStop = platform.tunSpecs.size
                nativeBridge.runCalls.set(0)

                controller.onEnabledChanged(toStop, enabled = false)
                awaitCondition { platform.tunSpecs.size > countBeforeStop }

                val reclaimedSpec = platform.tunSpecs.last()
                assertEquals(remainingId, reclaimedSpec.instanceName)
                assertEquals(remainingDisplayName, reclaimedSpec.displayName)
                assertEquals(expectedMode, reclaimedSpec.splitTunnelMode)
                assertEquals("Remaining network Rust core must not restart", 0, nativeBridge.runCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }
}
