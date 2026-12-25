package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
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
        private val instanceName: String,
        private val routesJson: String = "[]",
    ) : NativeEngineBridge {
        val runCalls = AtomicInteger(0)
        val retainCalls = AtomicInteger(0)

        // 10.144.144.2 = (10<<24)|(144<<16)|(144<<8)|2 = 177246210
        private val runningJson =
            """
            {
              "map": {
                "$instanceName": {
                  "running": true,
                  "my_node_info": {
                    "virtual_ipv4": {
                      "address": { "addr": 177246210 },
                      "network_length": 24
                    }
                  },
                  "routes": $routesJson,
                  "peers": []
                }
              }
            }
            """.trimIndent()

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
                assertTrue("0.0.0.0/0" in initialSpec.routes)

                nativeBridge.runCalls.set(0)
                nativeBridge.retainCalls.set(0)
                val countBeforeToggle = platform.tunSpecs.size

                // Enable Allow LAN access -> hot-rebuilds TUN with subtracted CIDRs, zero Rust restarts
                settingsSource.state.value = settingsSource.state.value.copy(allowLanAccess = true)
                awaitCondition {
                    platform.tunSpecs.size > countBeforeToggle &&
                        "0.0.0.0/0" !in platform.tunSpecs.last().routes
                }
                val lanSpec = platform.tunSpecs.last()
                assertFalse("0.0.0.0/0" in lanSpec.routes)
                assertTrue("10.144.144.0/24" in lanSpec.routes)
                assertTrue("192.168.50.0/24" in lanSpec.routes)
                assertTrue("1.0.0.0/8" in lanSpec.routes)
                assertEquals("Rust core must not restart on allowLanAccess toggle", 0, nativeBridge.runCalls.get())
                assertEquals("Rust core must not stop on allowLanAccess toggle", 0, nativeBridge.retainCalls.get())

                // Disable Allow LAN access -> restores full 0.0.0.0/0 route without Rust restarts
                val countAfterEnable = platform.tunSpecs.size
                settingsSource.state.value = settingsSource.state.value.copy(allowLanAccess = false)
                awaitCondition {
                    platform.tunSpecs.size > countAfterEnable &&
                        "0.0.0.0/0" in platform.tunSpecs.last().routes
                }
                assertEquals(0, nativeBridge.runCalls.get())
                assertEquals(0, nativeBridge.retainCalls.get())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }
}
