package com.easytier.android.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Implements(TileService::class)
class ControllableShadowTileService {
    private var tile: Tile? = null
    private var locked: Boolean = false
    var unlockAndRunCalls: Int = 0
        private set
    var pendingUnlockRunnable: Runnable? = null
        private set

    @Implementation
    protected fun getQsTile(): Tile {
        if (tile == null) {
            tile = Shadow.newInstanceOf(Tile::class.java)
        }
        return tile!!
    }

    @Implementation
    protected fun isLocked(): Boolean = locked

    fun setLocked(isLocked: Boolean) {
        locked = isLocked
    }

    @Implementation
    protected fun unlockAndRun(runnable: Runnable?) {
        unlockAndRunCalls++
        if (!locked) {
            runnable?.run()
        } else {
            pendingUnlockRunnable = runnable
        }
    }

    fun completeUnlock() {
        locked = false
        val pending = pendingUnlockRunnable
        pendingUnlockRunnable = null
        pending?.run()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControllableShadowTileService::class])
class QuickSettingsTileServiceTest {
    private lateinit var app: EasyTierApp
    private lateinit var originalController: VpnController
    private lateinit var testController: VpnController
    private lateinit var service: QuickSettingsTileService
    private lateinit var shadowTileService: ControllableShadowTileService
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qs-tile-test-io")
        }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val startEngineCount = AtomicInteger(0)
    private val stopAllEngineCount = AtomicInteger(0)

    private val enabledNetwork =
        SavedNetwork(
            id = "tile-test-net",
            enabled = true,
            config =
                NetworkConfig(
                    networkName = "tile-net",
                ),
        )

    @Before
    fun setUp() =
        runBlocking {
            app = RuntimeEnvironment.getApplication() as EasyTierApp
            val container = app.container
            originalController = container.vpnController

            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networksFlow = MutableStateFlow(listOf(enabledNetwork))

            val fakeBridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String = "{}"

                    override fun getLastError(): String? = null
                }
            val engine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge = fakeBridge,
                    ioDispatcher = ioDispatcher,
                )
            val connectivityBridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    private val lock =
                        object : NetworkConnectivityMonitor.MulticastLockHandle {
                            override val isHeld: Boolean = false

                            override fun acquire() = Unit

                            override fun release() = Unit
                        }

                    override fun querySystemConnectivity() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
                }
            val sleepMonitor =
                object : ScreenSleepController {
                    override var isStarted: Boolean = false
                        private set
                    override val screenInteractive: Boolean = true

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
            val serviceActions =
                object : VpnServiceActions {
                    override fun startVpn(
                        context: Context,
                        spec: TunSpec,
                    ) = Unit

                    override fun stopTun(context: Context) = Unit

                    override fun startForeground(
                        context: Context,
                        text: String,
                    ) = Unit

                    override fun stopForeground(context: Context) = Unit
                }

            testController =
                VpnController(
                    context = app,
                    engine = engine,
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = ioDispatcher,
                    connectivityBridge = connectivityBridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                    startEngineInstance = { _, _ ->
                        startEngineCount.incrementAndGet()
                        Result.success(Unit)
                    },
                    stopEngineInstance = {},
                    stopAllEngineInstances = {
                        stopAllEngineCount.incrementAndGet()
                    },
                )
            replaceVpnController(container, testController)

            container.networksRepository.save(enabledNetwork)
            container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                container.networksRepository.networks.first { list -> list.any { it.id == enabledNetwork.id && it.enabled } }
                container.settingsRepository.settings.first { !it.enableVpn }
            }

            service = Robolectric.buildService(QuickSettingsTileService::class.java).create().get()
            shadowTileService = Shadow.extract(service)
        }

    @After
    fun tearDown() {
        testController.shutdown()
        replaceVpnController(app.container, originalController)
        ioExecutor.shutdownNow()
    }

    @Test
    fun canceledUnlockLeavesRunningVpnUntouched() =
        runBlocking {
            testController.startService(listOf(enabledNetwork))
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }
            shadowTileService.setLocked(true)

            service.onClick()

            assertEquals(1, shadowTileService.unlockAndRunCalls)
            assertNotNull(shadowTileService.pendingUnlockRunnable)
            // Simulate user canceling authentication on lock screen (callback never runs)
            delay(50)
            assertTrue(testController.serviceRunning.value)
            assertEquals(0, stopAllEngineCount.get())
        }

    @Test
    fun canceledUnlockLeavesStoppedVpnUntouched() =
        runBlocking {
            assertFalse(testController.serviceRunning.value)
            shadowTileService.setLocked(true)

            service.onClick()

            assertEquals(1, shadowTileService.unlockAndRunCalls)
            assertNotNull(shadowTileService.pendingUnlockRunnable)
            // Simulate user canceling authentication on lock screen (callback never runs)
            delay(50)
            assertFalse(testController.serviceRunning.value)
            assertEquals(0, startEngineCount.get())
        }

    @Test
    fun completedUnlockStopsRunningVpn() =
        runBlocking {
            testController.startService(listOf(enabledNetwork))
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }
            shadowTileService.setLocked(true)

            service.onClick()

            assertEquals(1, shadowTileService.unlockAndRunCalls)
            assertTrue(testController.serviceRunning.value)
            assertEquals(0, stopAllEngineCount.get())

            shadowTileService.completeUnlock()

            awaitCondition { !testController.serviceRunning.value && stopAllEngineCount.get() == 1 }
            assertFalse(testController.serviceRunning.value)
            assertEquals(1, stopAllEngineCount.get())
        }

    @Test
    fun completedUnlockStartsStoppedVpn() =
        runBlocking {
            assertFalse(testController.serviceRunning.value)
            shadowTileService.setLocked(true)

            service.onClick()

            assertEquals(1, shadowTileService.unlockAndRunCalls)
            assertFalse(testController.serviceRunning.value)
            assertEquals(0, startEngineCount.get())

            shadowTileService.completeUnlock()

            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }
            assertTrue(testController.serviceRunning.value)
            assertEquals(1, startEngineCount.get())
        }

    @Test
    fun completedUnlockReadsCurrentRunningStateAfterUnlock() =
        runBlocking {
            assertFalse(testController.serviceRunning.value)
            shadowTileService.setLocked(true)

            service.onClick()
            assertEquals(1, shadowTileService.unlockAndRunCalls)

            // VPN starts elsewhere while the lock screen unlock prompt is still open
            testController.startService(listOf(enabledNetwork))
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }

            shadowTileService.completeUnlock()

            awaitCondition { !testController.serviceRunning.value && stopAllEngineCount.get() == 1 }
            assertFalse(testController.serviceRunning.value)
            assertEquals(1, stopAllEngineCount.get())
        }

    @Test
    fun unlockedDeviceTogglesImmediatelyWithoutDeferring() =
        runBlocking {
            assertFalse(testController.serviceRunning.value)
            shadowTileService.setLocked(false)

            service.onClick()

            assertEquals(1, shadowTileService.unlockAndRunCalls)
            assertNull(shadowTileService.pendingUnlockRunnable)
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }
            assertTrue(testController.serviceRunning.value)
        }

    @Test
    fun onTileAddedAndRemovedUpdateQuickTileAddedSetting() =
        runBlocking {
            val settingsRepo = app.container.settingsRepository
            settingsRepo.setQuickTileAdded(false)
            withTimeout(5_000) { settingsRepo.settings.first { !it.quickTileAdded } }

            service.onTileAdded()
            val added = withTimeout(5_000) { settingsRepo.settings.first { it.quickTileAdded } }
            assertTrue(added.quickTileAdded)

            service.onTileRemoved()
            val removed = withTimeout(5_000) { settingsRepo.settings.first { !it.quickTileAdded } }
            assertFalse(removed.quickTileAdded)
        }

    @Test
    fun onStartListeningMarksQuickTileAddedForExistingUsers() =
        runBlocking {
            val settingsRepo = app.container.settingsRepository
            settingsRepo.setQuickTileAdded(false)
            withTimeout(5_000) { settingsRepo.settings.first { !it.quickTileAdded } }

            service.onStartListening()
            val synced = withTimeout(5_000) { settingsRepo.settings.first { it.quickTileAdded } }
            assertTrue(synced.quickTileAdded)

            service.onStopListening()
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10)
            }
        }
    }

    private fun replaceVpnController(
        container: AppContainer,
        controller: VpnController,
    ) {
        val field = AppContainer::class.java.getDeclaredField("vpnController")
        field.isAccessible = true
        field.set(container, controller)
    }
}
