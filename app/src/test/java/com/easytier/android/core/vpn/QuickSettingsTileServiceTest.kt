package com.easytier.android.core.vpn

import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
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
    var startActivityAndCollapseCalls: Int = 0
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

    @Implementation
    protected fun startActivityAndCollapse(pendingIntent: PendingIntent) {
        startActivityAndCollapseCalls++
    }

    @Implementation
    protected fun startActivityAndCollapse(intent: Intent) {
        startActivityAndCollapseCalls++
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
    private var hasPhysicalNetwork: Boolean = true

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
                            hasPhysicalNetwork = hasPhysicalNetwork,
                            hasValidatedInternet = hasPhysicalNetwork,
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
    fun tearDown() =
        runBlocking {
            app.container.settingsRepository.setQuickTileAdded(false)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { !it.quickTileAdded }
            }
            testController.shutdown()
            replaceVpnController(app.container, originalController)
            ioExecutor.shutdownNow()
            Unit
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
    fun tileSubtitleReflectsStatesAndNoNetworkRemainsActionable() =
        runBlocking {
            ShadowToast.reset()
            app.container.networksRepository.save(enabledNetwork.copy(enabled = false))
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.none { it.enabled } }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.subtitle == app.getString(R.string.tile_subtitle_no_network)
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals(app.getString(R.string.tile_subtitle_no_network), service.qsTile.subtitle)

            service.onClick()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                ShadowToast.getTextOfLatestToast() == app.getString(R.string.tile_no_network)
            }
            assertEquals(app.getString(R.string.tile_no_network), ShadowToast.getTextOfLatestToast())

            app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)

            testController.startService(listOf(enabledNetwork))
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.tile_subtitle_active)
            }
            assertEquals(Tile.STATE_ACTIVE, service.qsTile.state)
            assertEquals(app.getString(R.string.tile_subtitle_active), service.qsTile.subtitle)
            service.onStopListening()
        }

    @Test
    fun offlineTapWithoutVpnPermissionShowsOfflineErrorWithoutLaunchingGrantTrampoline() =
        runBlocking {
            ShadowToast.reset()
            hasPhysicalNetwork = false
            val offlineController =
                VpnController(
                    context = app,
                    engine =
                        EasyTierEngine(
                            appContext = app,
                            nativeBridge =
                                object : NativeEngineBridge {
                                    override fun runNetworkInstance(config: String): Int = 0

                                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                                    override fun collectNetworkInfos(maxLength: Int): String = "{}"

                                    override fun getLastError(): String? = null
                                },
                            ioDispatcher = ioDispatcher,
                        ),
                    settingsFlow = MutableStateFlow(AppSettings(enableVpn = true)),
                    networksFlow = MutableStateFlow(listOf(enabledNetwork)),
                    setServiceDesiredRunning = {},
                    ioDispatcher = ioDispatcher,
                    connectivityBridge =
                        object : NetworkConnectivityMonitor.SystemBridge {
                            private val lock =
                                object : NetworkConnectivityMonitor.MulticastLockHandle {
                                    override val isHeld: Boolean = false

                                    override fun acquire() = Unit

                                    override fun release() = Unit
                                }

                            override fun querySystemConnectivity() =
                                NetworkConnectivityMonitor.ConnectivitySnapshot(
                                    hasPhysicalNetwork = false,
                                    hasValidatedInternet = false,
                                )

                            override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                            override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                            override fun isScreenInteractive(): Boolean = true

                            override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
                        },
                    sleepMonitorFactory = { _, _ ->
                        object : ScreenSleepController {
                            override var isStarted: Boolean = false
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
                    },
                    serviceActions =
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
                        },
                    startEngineInstance = { _, _ ->
                        startEngineCount.incrementAndGet()
                        Result.success(Unit)
                    },
                    stopEngineInstance = {},
                    stopAllEngineInstances = {},
                )
            replaceVpnController(app.container, offlineController)
            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            // Refresh connectivity monitor snapshot so hasPhysicalNetwork is false
            val monitorField = VpnController::class.java.getDeclaredField("connectivityMonitor")
            monitorField.isAccessible = true
            val monitor = monitorField.get(offlineController) as NetworkConnectivityMonitor
            monitor.querySnapshot()
            assertFalse(monitor.hasPhysicalNetwork.value)
            assertNotNull("Expected VPN permission to be missing in test", offlineController.needsPermission())

            try {
                shadowTileService.setLocked(false)
                service.onClick()

                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.error_no_network)
                }
                assertEquals(app.getString(R.string.error_no_network), ShadowToast.getTextOfLatestToast())
                assertEquals(0, shadowTileService.startActivityAndCollapseCalls)
                assertNull(shadowOf(app).nextStartedActivity)
                assertEquals(0, startEngineCount.get())
            } finally {
                offlineController.shutdown()
                replaceVpnController(app.container, testController)
            }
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

    @Test
    fun coldStartListeningLeavesVpnControllerAndEngineUninitializedAndTransitionsOnClick() =
        runBlocking {
            ShadowToast.reset()
            val coldApp = createColdAppWithLazyController()
            val coldService = createTileServiceBoundTo(coldApp)
            try {
                app.container.networksRepository.save(enabledNetwork.copy(enabled = false))
                app.container.settingsRepository.setQuickTileAdded(false)
                withTimeout(5_000) {
                    app.container.networksRepository.networks
                        .first { list -> list.none { it.enabled } }
                    app.container.settingsRepository.settings
                        .first { !it.quickTileAdded }
                }

                coldService.onStartListening()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_no_network)
                }
                val synced =
                    withTimeout(5_000) {
                        coldApp.container.settingsRepository.settings
                            .first { it.quickTileAdded }
                    }
                assertTrue(synced.quickTileAdded)
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // Tapping when no networks are enabled must show toast without initializing VpnController
                coldService.onClick()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.tile_no_network)
                }
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // Enabling a network updates subtitle while keeping VpnController and EasyTierEngine uninitialized
                app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                }
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // Tapping while shade stays open initializes VpnController and transitions tile to ACTIVE
                coldService.onClick()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldApp.container.isVpnControllerInitialized &&
                        testController.serviceRunning.value &&
                        coldService.qsTile.state == Tile.STATE_ACTIVE &&
                        coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_active)
                }
                assertTrue(coldApp.container.isVpnControllerInitialized)
                assertEquals(Tile.STATE_ACTIVE, coldService.qsTile.state)
                assertEquals(app.getString(R.string.tile_subtitle_active), coldService.qsTile.subtitle)
            } finally {
                coldService.onStopListening()
                coldApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                ShadowLooper.idleMainLooper()
            }
        }

    @Test
    fun externalVpnControllerStartTransitionsLazyListeningTileToActive() =
        runBlocking {
            val coldApp = createColdAppWithLazyController()
            val coldService = createTileServiceBoundTo(coldApp)
            try {
                coldService.onStartListening()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                }
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // External component initializes VpnController and starts VPN while Quick Settings shade is open
                coldApp.container.vpnController.startService(listOf(enabledNetwork))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.state == Tile.STATE_ACTIVE &&
                        coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_active)
                }
                assertTrue(coldApp.container.isVpnControllerInitialized)
                assertEquals(Tile.STATE_ACTIVE, coldService.qsTile.state)
                assertEquals(app.getString(R.string.tile_subtitle_active), coldService.qsTile.subtitle)
            } finally {
                coldService.onStopListening()
                coldApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                ShadowLooper.idleMainLooper()
            }
        }

    private fun createColdAppWithLazyController(): EasyTierApp {
        val coldApp = EasyTierApp()
        val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        attachMethod.invoke(coldApp, app)
        coldApp.onCreate()
        val lazyField = AppContainer::class.java.getDeclaredField("vpnControllerLazy")
        lazyField.isAccessible = true
        lazyField.set(coldApp.container, lazy { testController })
        return coldApp
    }

    private fun createTileServiceBoundTo(targetApp: EasyTierApp): QuickSettingsTileService {
        val coldService = Robolectric.buildService(QuickSettingsTileService::class.java).create().get()
        val baseField = ContextWrapper::class.java.getDeclaredField("mBase")
        baseField.isAccessible = true
        val appContextWrapper =
            object : ContextWrapper(targetApp) {
                override fun getApplicationContext(): Context = targetApp
            }
        baseField.set(coldService, appContextWrapper)
        Shadow.extract<ControllableShadowTileService>(coldService).setLocked(false)
        return coldService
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
        val field = AppContainer::class.java.getDeclaredField("vpnControllerLazy")
        field.isAccessible = true
        field.set(container, lazyOf(controller))
    }
}
