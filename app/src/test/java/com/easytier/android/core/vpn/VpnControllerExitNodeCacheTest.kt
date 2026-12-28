package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksSource
import com.easytier.android.data.store.SettingsSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class VpnControllerExitNodeCacheTest {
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

    private class FakeScreenSleepMonitor : ScreenSleepController {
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

    private data class NotificationEvent(
        val fromStartTun: Boolean,
        val activeNetworkNames: List<String>,
        val exitNodeLabel: String?,
    )

    private class RecordingPlatformBridge : VpnPlatformBridge {
        val events = CopyOnWriteArrayList<NotificationEvent>()
        val elapsedMs = AtomicLong(1_000L)

        override fun prepareVpn(): Intent? = null

        override fun startVpnTun(spec: TunSpec) {
            events.add(NotificationEvent(true, listOf(spec.displayName), null))
        }

        override fun startVpnTun(
            spec: TunSpec,
            activeNetworkNames: List<String>,
            activeExitNodeLabel: String?,
        ) {
            events.add(NotificationEvent(true, activeNetworkNames, activeExitNodeLabel))
        }

        override fun updateVpnNotification(
            displayName: String,
            activeNetworkNames: List<String>,
            activeExitNodeLabel: String?,
        ) {
            events.add(NotificationEvent(false, activeNetworkNames, activeExitNodeLabel))
        }

        override fun stopVpnTun() = Unit

        override fun startForegroundService(text: String) = Unit

        override fun stopForegroundService() = Unit

        override fun showToast(message: String) = Unit

        override fun getString(
            resId: Int,
            vararg formatArgs: Any,
        ): String =
            if (resId == R.string.vpn_state_exit_node_hosting_label && formatArgs.isNotEmpty()) {
                "Hosting(${formatArgs[0]})"
            } else {
                "res:$resId"
            }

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

    private class MutableInfosNativeBridge(
        initialJson: String,
    ) : NativeEngineBridge {
        val infosJson = AtomicReference(initialJson)

        override fun runNetworkInstance(config: String): Int = 0

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

        override fun collectNetworkInfos(maxLength: Int): String = infosJson.get()

        override fun getLastError(): String? = null
    }

    private fun ipv4Int(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): Long = ((a.toLong() shl 24) or (b.toLong() shl 16) or (c.toLong() shl 8) or d.toLong()) and 0xFFFFFFFFL

    private fun routeJson(
        peerId: Int,
        addr: Long,
        hostname: String,
        proxyCidrs: List<String>,
        cost: Int = 1,
        nextHopPeerId: Int = peerId,
    ): String {
        val cidrsJson = proxyCidrs.joinToString(",") { "\"$it\"" }
        return """
            {
              "peer_id": $peerId,
              "ipv4_addr": { "address": { "addr": $addr }, "network_length": 24 },
              "next_hop_peer_id": $nextHopPeerId,
              "cost": $cost,
              "proxy_cidrs": [$cidrsJson],
              "hostname": "$hostname"
            }
            """.trimIndent()
    }

    private fun singleInstanceJson(
        instanceId: String,
        virtualIpv4: Long,
        routesJson: String,
    ): String =
        """
        {
          "map": {
            "$instanceId": {
              "running": true,
              "my_node_info": {
                "virtual_ipv4": { "address": { "addr": $virtualIpv4 }, "network_length": 24 },
                "hostname": "local-phone"
              },
              "routes": [$routesJson],
              "peers": []
            }
          }
        }
        """.trimIndent()

    @Test
    fun costAndNextHopUpdatesPerformZeroExitNodeScansAndTransitionsScanOnce() =
        runBlocking {
            val localIp = ipv4Int(10, 144, 144, 2)
            val exitPeerIp = ipv4Int(10, 144, 144, 5)
            val net =
                SavedNetwork(
                    id = "net-1",
                    config =
                        NetworkConfig(
                            networkName = "home",
                            networkingMethod = NetworkingMethod.Manual,
                            peerUrls = listOf("tcp://1.2.3.4:11010"),
                            exitNodes = listOf("10.144.144.5"),
                        ),
                )
            val bridge =
                MutableInfosNativeBridge(
                    singleInstanceJson(
                        instanceId = net.id,
                        virtualIpv4 = localIp,
                        routesJson =
                            routeJson(
                                peerId = 10,
                                addr = exitPeerIp,
                                hostname = "tokyo-gw",
                                proxyCidrs = listOf("0.0.0.0/0"),
                                cost = 1,
                                nextHopPeerId = 10,
                            ),
                    ),
                )
            val engine = EasyTierEngine(nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settings = FakeSettingsSource(AppSettings(enableVpn = true))
            val networks = FakeNetworksSource(listOf(net))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settings,
                    networksSource = networks,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = "com.easytier.android",
                )

            try {
                assertTrue(controller.startService(listOf(net)).isSuccess)
                withTimeout(5_000L) {
                    while (controller.tileRuntimeContext.value.activeExitNodeLabel != "tokyo-gw" ||
                        controller.lifecycleState.value != ServiceLifecycleState.Running
                    ) {
                        delay(10L)
                    }
                }
                // Allow any trailing collector pass from startup to settle.
                delay(50L)

                // 1) Cost and nextHopPeerId changes only -> EasyTierEngine emits topologyStates,
                //    but TunPlanInputSnapshot.matches skips TUN planning and exit-node scanning.
                val scansBeforeCostUpdate = controller.remoteExitNodeScanCount.get()
                val tilePublishesBeforeCostUpdate = controller.tileRuntimeContextPublishCount.get()
                val eventsBeforeCostUpdate = platform.events.size

                for (step in 2..4) {
                    bridge.infosJson.set(
                        singleInstanceJson(
                            instanceId = net.id,
                            virtualIpv4 = localIp,
                            routesJson =
                                routeJson(
                                    peerId = 10,
                                    addr = exitPeerIp,
                                    hostname = "tokyo-gw",
                                    proxyCidrs = listOf("0.0.0.0/0"),
                                    cost = step,
                                    nextHopPeerId = 100 + step,
                                ),
                        ),
                    )
                    engine.refreshStatusNow()
                    withTimeout(5_000L) {
                        while (
                            (engine.topologyStates.value[net.id] as? com.easytier.android.core.engine.InstanceState.Running)
                                ?.info
                                ?.routes
                                ?.firstOrNull()
                                ?.cost != step.toLong()
                        ) {
                            delay(10L)
                        }
                    }
                }
                delay(50L)

                assertEquals(
                    "Cost/nextHopPeerId-only updates must trigger zero remote exit-node scans",
                    scansBeforeCostUpdate,
                    controller.remoteExitNodeScanCount.get(),
                )
                assertEquals(
                    "Cost/nextHopPeerId-only updates must not republish tileRuntimeContext",
                    tilePublishesBeforeCostUpdate,
                    controller.tileRuntimeContextPublishCount.get(),
                )
                assertEquals(
                    "Cost/nextHopPeerId-only updates must not trigger TUN/notification updates",
                    eventsBeforeCostUpdate,
                    platform.events.size,
                )

                // 2) Hostname-only exit label transition ("tokyo-gw" -> "osaka-gw"):
                //    runs remote exit-node scan exactly once, updates notification & tile once,
                //    and reconcileLifecycleStateLocked skips redundant tile publish.
                val scansBeforeRename = controller.remoteExitNodeScanCount.get()
                val tilePublishesBeforeRename = controller.tileRuntimeContextPublishCount.get()

                bridge.infosJson.set(
                    singleInstanceJson(
                        instanceId = net.id,
                        virtualIpv4 = localIp,
                        routesJson =
                            routeJson(
                                peerId = 10,
                                addr = exitPeerIp,
                                hostname = "osaka-gw",
                                proxyCidrs = listOf("0.0.0.0/0"),
                                cost = 5,
                                nextHopPeerId = 104,
                            ),
                    ),
                )
                engine.refreshStatusNow()
                withTimeout(5_000L) {
                    while (controller.tileRuntimeContext.value.activeExitNodeLabel != "osaka-gw") {
                        delay(10L)
                    }
                }
                delay(50L)

                assertEquals("osaka-gw", platform.events.last().exitNodeLabel)
                assertEquals("osaka-gw", controller.tileRuntimeContext.value.activeExitNodeLabel)
                assertEquals(
                    "Exit label hostname transition must run per-network remote exit-node scan exactly once",
                    scansBeforeRename + 1,
                    controller.remoteExitNodeScanCount.get(),
                )
                assertEquals(
                    "Exit label transition with unchanged lifecycleState must publish tileRuntimeContext once",
                    tilePublishesBeforeRename + 1,
                    controller.tileRuntimeContextPublishCount.get(),
                )

                // 3) Exit node stops advertising 0.0.0.0/0 (TUN + notification transition to null):
                //    scans once and publishes tileRuntimeContext once.
                val scansBeforeWithdraw = controller.remoteExitNodeScanCount.get()
                val tilePublishesBeforeWithdraw = controller.tileRuntimeContextPublishCount.get()

                bridge.infosJson.set(
                    singleInstanceJson(
                        instanceId = net.id,
                        virtualIpv4 = localIp,
                        routesJson =
                            routeJson(
                                peerId = 10,
                                addr = exitPeerIp,
                                hostname = "osaka-gw",
                                proxyCidrs = listOf("192.168.10.0/24"),
                                cost = 4,
                                nextHopPeerId = 104,
                            ),
                    ),
                )
                engine.refreshStatusNow()
                withTimeout(5_000L) {
                    while (controller.tileRuntimeContext.value.activeExitNodeLabel != null) {
                        delay(10L)
                    }
                }
                delay(50L)

                assertNull(platform.events.last().exitNodeLabel)
                assertNull(controller.tileRuntimeContext.value.activeExitNodeLabel)
                assertEquals(
                    "Exit node withdrawal transition must run per-network remote exit-node scan exactly once",
                    scansBeforeWithdraw + 1,
                    controller.remoteExitNodeScanCount.get(),
                )
                assertEquals(
                    "Exit node withdrawal with unchanged lifecycleState must publish tileRuntimeContext once",
                    tilePublishesBeforeWithdraw + 1,
                    controller.tileRuntimeContextPublishCount.get(),
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun multiNetworkCombinesCachedRemoteLabelsAndDynamicHostingDisplayNames() =
        runBlocking {
            val localIp1 = ipv4Int(10, 144, 144, 2)
            val localIp2 = ipv4Int(10, 144, 145, 2)
            val exitPeerIp = ipv4Int(10, 144, 144, 5)
            val remoteNet =
                SavedNetwork(
                    id = "net-remote",
                    config =
                        NetworkConfig(
                            networkName = "office",
                            networkingMethod = NetworkingMethod.Manual,
                            peerUrls = listOf("tcp://1.2.3.4:11010"),
                            exitNodes = listOf("10.144.144.5"),
                        ),
                )
            val hostingNet =
                SavedNetwork(
                    id = "net-host",
                    config =
                        NetworkConfig(
                            networkName = "home",
                            networkingMethod = NetworkingMethod.Manual,
                            peerUrls = listOf("tcp://1.2.3.5:11010"),
                            enableExitNode = true,
                        ),
                )
            val dualJson =
                """
                {
                  "map": {
                    "${remoteNet.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localIp1 }, "network_length": 24 },
                        "hostname": "local-phone"
                      },
                      "routes": [${
                    routeJson(
                        peerId = 10,
                        addr = exitPeerIp,
                        hostname = "tokyo-gw",
                        proxyCidrs = listOf("0.0.0.0/0"),
                    )
                }],
                      "peers": []
                    },
                    "${hostingNet.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localIp2 }, "network_length": 24 },
                        "hostname": "local-phone"
                      },
                      "routes": [],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()

            val bridge = MutableInfosNativeBridge(dualJson)
            val engine = EasyTierEngine(nativeBridge = bridge, ioDispatcher = Dispatchers.IO)
            val settings = FakeSettingsSource(AppSettings(enableVpn = true))
            val networks = FakeNetworksSource(listOf(remoteNet, hostingNet))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settings,
                    networksSource = networks,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = "com.easytier.android",
                )

            try {
                assertTrue(controller.startService(listOf(remoteNet, hostingNet)).isSuccess)
                withTimeout(5_000L) {
                    while (controller.tileRuntimeContext.value.activeExitNodeLabel != "tokyo-gw, Hosting(home)") {
                        delay(10L)
                    }
                }
                delay(50L)

                // Renaming hosting network updates combined label without rescanning remote exit routes.
                val scansBeforeRename = controller.remoteExitNodeScanCount.get()
                val renamedHosting = hostingNet.copy(config = hostingNet.config.copy(networkName = "studio"))
                networks.state.value = listOf(remoteNet, renamedHosting)
                withTimeout(5_000L) {
                    while (controller.tileRuntimeContext.value.activeExitNodeLabel != "tokyo-gw, Hosting(studio)") {
                        delay(10L)
                    }
                }
                assertEquals("tokyo-gw, Hosting(studio)", controller.resolveActiveExitNodeLabel())
                assertEquals(
                    "Hosting displayName change must reuse cached remote exit label without rescanning",
                    scansBeforeRename,
                    controller.remoteExitNodeScanCount.get(),
                )
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }
}
