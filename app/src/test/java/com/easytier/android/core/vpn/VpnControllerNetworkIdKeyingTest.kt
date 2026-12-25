package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tomlj.Toml
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VpnControllerNetworkIdKeyingTest {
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
        val foregroundTexts = CopyOnWriteArrayList<String>()
        val toasts = CopyOnWriteArrayList<String>()
        val logs = CopyOnWriteArrayList<String>()
        val stopVpnTunCalls = AtomicInteger(0)
        val stopForegroundCalls = AtomicInteger(0)
        val elapsedMs = AtomicLong(1_000L)

        override fun prepareVpn(): Intent? = null

        override fun startVpnTun(spec: TunSpec) {
            tunSpecs.add(spec)
        }

        override fun stopVpnTun() {
            stopVpnTunCalls.incrementAndGet()
        }

        override fun startForegroundService(text: String) {
            foregroundTexts.add(text)
        }

        override fun stopForegroundService() {
            stopForegroundCalls.incrementAndGet()
        }

        override fun showToast(message: String) {
            toasts.add(message)
        }

        override fun getString(
            resId: Int,
            vararg formatArgs: Any,
        ): String =
            if (formatArgs.isEmpty()) {
                "res:$resId"
            } else {
                "res:$resId(${formatArgs.joinToString(",")})"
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
        ) {
            logs.add(msg)
        }

        override fun logI(
            tag: String,
            msg: String,
        ) {
            logs.add(msg)
        }

        override fun logW(
            tag: String,
            msg: String,
        ) {
            logs.add(msg)
        }

        override fun logE(
            tag: String,
            msg: String,
            throwable: Throwable?,
        ) {
            logs.add(msg)
        }
    }

    private class RecordingNativeBridge(
        private val failInstanceName: String? = null,
    ) : NativeEngineBridge {
        val startedConfigs = CopyOnWriteArrayList<String>()
        val retainedSnapshots = CopyOnWriteArrayList<List<String>>()
        private val activeInstances = linkedSetOf<String>()

        override fun runNetworkInstance(config: String): Int {
            startedConfigs.add(config)
            val parsed = Toml.parse(config)
            val instanceName = parsed.getString("instance_name") ?: return -1
            if (failInstanceName != null && instanceName == failInstanceName) {
                return -1
            }
            synchronized(activeInstances) {
                activeInstances.add(instanceName)
            }
            return 0
        }

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
            val keep = instanceNames?.toList().orEmpty()
            retainedSnapshots.add(keep)
            synchronized(activeInstances) {
                activeInstances.retainAll(keep.toSet())
            }
            return 0
        }

        override fun collectNetworkInfos(maxLength: Int): String {
            val snapshot = synchronized(activeInstances) { activeInstances.toList() }
            return buildString {
                append("""{"map":{""")
                snapshot.forEachIndexed { idx, name ->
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
                          "routes": [],
                          "peers": []
                        }
                        """.trimIndent(),
                    )
                }
                append("}}")
            }
        }

        override fun getLastError(): String = "native start boom"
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
    fun `renaming running network and applying restarts same id without orphan or port drift`() =
        runBlocking {
            val netId = "550e8400-e29b-41d4-a716-446655440001"
            val initial =
                SavedNetwork(
                    id = netId,
                    config =
                        NetworkConfig(
                            instanceId = netId,
                            networkName = "office",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                )
            val logStore = DiagnosticLogStore()
            val nativeBridge = RecordingNativeBridge()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                    diagnosticLogStore = logStore,
                )
            val networksSource = FakeNetworksSource(listOf(initial))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            AppSettings(
                                enableVpn = true,
                                splitTunnelMode = SplitTunnelMode.Off,
                                idleSleepMinutes = 0,
                            ),
                        ),
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                )
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(initial)).isSuccess)
                awaitCondition { platform.tunSpecs.isNotEmpty() }

                val initialSpec = platform.tunSpecs.last()
                assertEquals(netId, initialSpec.instanceName)
                assertEquals("office", initialSpec.displayName)
                val initialToml = Toml.parse(nativeBridge.startedConfigs.single())
                assertEquals(netId, initialToml.getString("instance_name"))
                assertEquals("office", initialToml.getString("network_identity.network_name"))
                assertEquals("tcp://0.0.0.0:11010", initialToml.getArray("listeners")?.getString(0))

                // Rename network and Save & apply (same id, same listener port).
                val renamed =
                    initial.copy(
                        config = initial.config.copy(networkName = "office-renamed"),
                    )
                networksSource.state.value = listOf(renamed)
                controller.onEnabledChanged(renamed, true)

                awaitCondition { nativeBridge.startedConfigs.size >= 2 }
                awaitCondition { platform.tunSpecs.lastOrNull()?.displayName == "office-renamed" }

                // Only one runtime instance keyed by netId; no orphan under old name.
                assertEquals(setOf(netId), engine.states.value.keys)
                assertTrue(engine.states.value[netId] is InstanceState.Running)

                // Restarted TOML keeps stable instance_name = netId, updated network_name, and original port 11010 (no drift).
                val restartedToml = Toml.parse(nativeBridge.startedConfigs.last())
                assertEquals(netId, restartedToml.getString("instance_name"))
                assertEquals("office-renamed", restartedToml.getString("network_identity.network_name"))
                assertEquals("tcp://0.0.0.0:11010", restartedToml.getArray("listeners")?.getString(0))

                // Diagnostic logs must use human-readable names and never expose raw UUID.
                val allLogs = logStore.entries.value.map { it.message } + platform.logs
                assertTrue("Expected office or office-renamed in logs: $allLogs", allLogs.any { it.contains("office") })
                assertFalse("Logs must not leak raw UUID $netId: $allLogs", allLogs.any { it.contains(netId) })
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `renaming without apply keeps running instance linked and deleting tears down VPN`() =
        runBlocking {
            val netId = "550e8400-e29b-41d4-a716-446655440002"
            val initial =
                SavedNetwork(
                    id = netId,
                    config =
                        NetworkConfig(
                            instanceId = netId,
                            networkName = "home",
                            networkingMethod = NetworkingMethod.Standalone,
                            listenerUrls = listOf("tcp://0.0.0.0:11010"),
                        ),
                    enabled = true,
                )
            val nativeBridge = RecordingNativeBridge()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val networksSource = FakeNetworksSource(listOf(initial))
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            AppSettings(
                                enableVpn = true,
                                splitTunnelMode = SplitTunnelMode.Off,
                                idleSleepMinutes = 0,
                            ),
                        ),
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                )
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(initial)).isSuccess)
                awaitCondition { platform.tunSpecs.isNotEmpty() }

                // Plain Save (rename persisted in store without calling onNetworkEnabledChanged).
                val renamed = initial.copy(config = initial.config.copy(networkName = "home-v2"))
                networksSource.state.value = listOf(renamed)
                delay(80L)

                // Active instance stays running and linked by netId; no restart happened.
                assertEquals(1, nativeBridge.startedConfigs.size)
                assertTrue(controller.serviceRunning.value)
                assertTrue(engine.states.value[netId] is InstanceState.Running)

                // Delete the renamed network -> stops background instance by id and tears down VPN.
                controller.stopNetwork(renamed)
                networksSource.state.value = emptyList()

                awaitCondition {
                    !controller.serviceRunning.value &&
                        platform.stopVpnTunCalls.get() >= 1 &&
                        platform.stopForegroundCalls.get() >= 1
                }
                assertTrue(platform.stopVpnTunCalls.get() >= 1)
                assertTrue(platform.stopForegroundCalls.get() >= 1)
                assertFalse(engine.states.value[netId] is InstanceState.Running)
                assertEquals(emptyList<String>(), nativeBridge.retainedSnapshots.last())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun `no-TUN notification and startup error messages display networkName instead of UUID`() =
        runBlocking {
            val okId = "550e8400-e29b-41d4-a716-446655440003"
            val failId = "550e8400-e29b-41d4-a716-446655440004"
            val okNet =
                SavedNetwork(
                    id = okId,
                    config =
                        NetworkConfig(
                            instanceId = okId,
                            networkName = "Office Direct",
                            networkingMethod = NetworkingMethod.Standalone,
                        ),
                    enabled = true,
                )
            val failNet =
                SavedNetwork(
                    id = failId,
                    config =
                        NetworkConfig(
                            instanceId = failId,
                            networkName = "Broken Net",
                            networkingMethod = NetworkingMethod.Standalone,
                        ),
                    enabled = true,
                )
            val nativeBridge = RecordingNativeBridge(failInstanceName = failId)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                )
            val platform = RecordingPlatformBridge()
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource =
                        FakeSettingsSource(
                            AppSettings(
                                enableVpn = false,
                                idleSleepMinutes = 0,
                            ),
                        ),
                    networksSource = FakeNetworksSource(listOf(okNet, failNet)),
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor() },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor() },
                    dispatcher = Dispatchers.IO,
                )
            val collectedErrors = CopyOnWriteArrayList<String>()
            val errorCollector = launch(Dispatchers.IO) { controller.serviceErrors.collect { collectedErrors.add(it) } }
            try {
                assertTrue(controller.startServiceWithNetworksAndAwait(listOf(okNet)).isSuccess)
                awaitCondition { platform.foregroundTexts.isNotEmpty() }
                val fgText = platform.foregroundTexts.last()
                assertTrue("Expected Office Direct in notification: $fgText", fgText.contains("Office Direct"))
                assertFalse("Notification must not leak UUID: $fgText", fgText.contains(okId))

                // Now trigger a failed start on failNet and verify error uses "Broken Net", not failId.
                controller.onEnabledChanged(failNet, true)
                awaitCondition { collectedErrors.isNotEmpty() }
                val errText = collectedErrors.last()
                assertTrue("Expected Broken Net in error: $errText", errText.contains("Broken Net"))
                assertFalse("Error must not leak UUID: $errText", errText.contains(failId))
            } finally {
                errorCollector.cancel()
                controller.shutdown()
                engine.shutdown()
            }
        }
}
