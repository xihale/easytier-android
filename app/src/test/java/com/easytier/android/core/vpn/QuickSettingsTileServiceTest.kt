package com.easytier.android.core.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import java.time.Duration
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
    var lastStartedPendingIntent: PendingIntent? = null
        private set
    var lastStartedIntent: Intent? = null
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
        lastStartedPendingIntent = pendingIntent
    }

    @Implementation
    protected fun startActivityAndCollapse(intent: Intent) {
        startActivityAndCollapseCalls++
        lastStartedIntent = intent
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
    fun manifestDeclaresToggleableTileMetadataWithoutActiveTileMode() {
        val component = ComponentName(app, QuickSettingsTileService::class.java)
        val serviceInfo =
            app.packageManager.getServiceInfo(
                component,
                PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        val metaData = serviceInfo.metaData
        assertNotNull("Expected QuickSettingsTileService manifest metadata", metaData)
        assertTrue(metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE, false))
        assertFalse(metaData.getBoolean(TileService.META_DATA_ACTIVE_TILE, false))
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
            assertEquals(app.getString(R.string.tile_label), service.qsTile.label)
            assertEquals(app.getString(R.string.tile_subtitle_no_network), service.qsTile.subtitle)
            assertEquals(
                app.getString(
                    R.string.tile_cd_summary,
                    app.getString(R.string.tile_label),
                    app.getString(R.string.tile_subtitle_no_network),
                ),
                service.qsTile.contentDescription,
            )

            service.onClick()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                ShadowToast.getTextOfLatestToast() == app.getString(R.string.tile_no_network)
            }
            assertEquals(app.getString(R.string.tile_no_network), ShadowToast.getTextOfLatestToast())
            assertEquals(1, shadowTileService.startActivityAndCollapseCalls)
            val launchedPendingIntent = shadowTileService.lastStartedPendingIntent
            assertNotNull("Expected PendingIntent launch when no network is enabled", launchedPendingIntent)
            val launchedIntent = shadowOf(launchedPendingIntent).savedIntent
            assertEquals(MainActivity::class.java.name, launchedIntent.component?.className)
            assertTrue((launchedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            assertTrue((launchedIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)

            app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive) &&
                    service.qsTile.label == enabledNetwork.config.networkName
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
            assertEquals(
                app.getString(
                    R.string.tile_cd_network_summary,
                    enabledNetwork.config.networkName,
                    app.getString(R.string.tile_subtitle_inactive),
                ),
                service.qsTile.contentDescription,
            )

            testController.startService(listOf(enabledNetwork))
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.tile_subtitle_starting)
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
            assertEquals(app.getString(R.string.tile_subtitle_starting), service.qsTile.subtitle)
            assertEquals(
                app.getString(
                    R.string.tile_cd_network_summary,
                    enabledNetwork.config.networkName,
                    app.getString(R.string.tile_subtitle_starting),
                ),
                service.qsTile.contentDescription,
            )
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

                // Tapping when no networks are enabled must launch MainActivity and show toast without initializing VpnController
                val coldShadow: ControllableShadowTileService = Shadow.extract(coldService)
                coldService.onClick()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.tile_no_network)
                }
                assertEquals(1, coldShadow.startActivityAndCollapseCalls)
                val coldPendingIntent = coldShadow.lastStartedPendingIntent
                assertNotNull("Expected PendingIntent launch on cold no-network tap", coldPendingIntent)
                val coldLaunchIntent = shadowOf(coldPendingIntent).savedIntent
                assertEquals(MainActivity::class.java.name, coldLaunchIntent.component?.className)
                assertTrue((coldLaunchIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
                assertTrue((coldLaunchIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // Enabling a network updates label and subtitle while keeping VpnController and EasyTierEngine uninitialized
                app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive) &&
                        coldService.qsTile.label == enabledNetwork.config.networkName
                }
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertEquals(enabledNetwork.config.networkName, coldService.qsTile.label)
                assertEquals(
                    app.getString(
                        R.string.tile_cd_network_summary,
                        enabledNetwork.config.networkName,
                        app.getString(R.string.tile_subtitle_inactive),
                    ),
                    coldService.qsTile.contentDescription,
                )
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // Tapping while shade stays open initializes VpnController and transitions tile to STARTING (INACTIVE)
                coldService.onClick()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldApp.container.isVpnControllerInitialized &&
                        testController.serviceRunning.value &&
                        coldService.qsTile.state == Tile.STATE_INACTIVE &&
                        coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_starting)
                }
                assertTrue(coldApp.container.isVpnControllerInitialized)
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertEquals(enabledNetwork.config.networkName, coldService.qsTile.label)
                assertEquals(app.getString(R.string.tile_subtitle_starting), coldService.qsTile.subtitle)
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
                    coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive) &&
                        coldService.qsTile.label == enabledNetwork.config.networkName
                }
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertEquals(enabledNetwork.config.networkName, coldService.qsTile.label)
                assertFalse(coldApp.container.isVpnControllerInitialized)
                assertFalse(coldApp.container.isEngineInitialized)

                // External component initializes VpnController and starts VPN while Quick Settings shade is open
                coldApp.container.vpnController.startService(listOf(enabledNetwork))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    coldService.qsTile.state == Tile.STATE_INACTIVE &&
                        coldService.qsTile.subtitle == app.getString(R.string.tile_subtitle_starting)
                }
                assertTrue(coldApp.container.isVpnControllerInitialized)
                assertEquals(Tile.STATE_INACTIVE, coldService.qsTile.state)
                assertEquals(enabledNetwork.config.networkName, coldService.qsTile.label)
                assertEquals(app.getString(R.string.tile_subtitle_starting), coldService.qsTile.subtitle)
            } finally {
                coldService.onStopListening()
                coldApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                ShadowLooper.idleMainLooper()
            }
        }

    @Test
    fun multiNetworkSelectionAndRunningDisplayNetworkCountAndAccessibility() =
        runBlocking {
            val secondNetwork =
                SavedNetwork(
                    id = "tile-test-net-2",
                    enabled = true,
                    config = NetworkConfig(networkName = "work-net"),
                )
            val localAddr = ClashRouteGenerator.parseIpv4("10.144.144.2")!!
            val runningJson =
                """
                {
                  "map": {
                    "${enabledNetwork.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [],
                      "peers": []
                    },
                    "${secondNetwork.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()
            val (liveEngine, liveController) =
                createLiveController(
                    enableVpn = false,
                    networks = listOf(enabledNetwork, secondNetwork),
                    infosProvider = { runningJson },
                )
            replaceVpnController(app.container, liveController)
            app.container.networksRepository.save(secondNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.count { it.enabled } == 2 }
            }

            try {
                service.onStartListening()
                val expectedCountLabel =
                    app.resources.getQuantityString(R.plurals.tile_label_multi_networks, 2, 2)
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.label == expectedCountLabel &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                }
                assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
                assertEquals(
                    app.getString(
                        R.string.tile_cd_network_summary,
                        expectedCountLabel,
                        app.getString(R.string.tile_subtitle_inactive),
                    ),
                    service.qsTile.contentDescription,
                )

                liveController.startService(listOf(enabledNetwork, secondNetwork))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.state == Tile.STATE_ACTIVE &&
                        service.qsTile.label == expectedCountLabel &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_active)
                }
                assertEquals(
                    app.getString(
                        R.string.tile_cd_network_summary,
                        expectedCountLabel,
                        app.getString(R.string.tile_subtitle_active),
                    ),
                    service.qsTile.contentDescription,
                )
            } finally {
                service.onStopListening()
                liveController.shutdown()
                liveEngine.shutdown()
                app.container.networksRepository.delete(secondNetwork.id)
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun activeExitNodeShownInSubtitleAndClearedOnStop() =
        runBlocking {
            val exitPeerIp = "10.144.144.5"
            val exitPeerAddr = ClashRouteGenerator.parseIpv4(exitPeerIp)!!
            val localAddr = ClashRouteGenerator.parseIpv4("10.144.144.2")!!
            val exitNetwork =
                SavedNetwork(
                    id = "tile-exit-net",
                    enabled = true,
                    config =
                        NetworkConfig(
                            networkName = "home",
                            exitNodes = listOf(exitPeerIp),
                        ),
                )
            val exitJson =
                """
                {
                  "map": {
                    "${exitNetwork.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [
                        {
                          "peer_id": 10,
                          "ipv4_addr": { "address": { "addr": $exitPeerAddr }, "network_length": 24 },
                          "proxy_cidrs": ["0.0.0.0/0"],
                          "hostname": "tokyo-gw"
                        }
                      ],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()
            val (liveEngine, liveController) =
                createLiveController(
                    enableVpn = true,
                    networks = listOf(exitNetwork),
                    infosProvider = { exitJson },
                )
            replaceVpnController(app.container, liveController)
            app.container.networksRepository.save(enabledNetwork.copy(enabled = false))
            app.container.networksRepository.save(exitNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks.first { list ->
                    list.filter { it.enabled }.map { it.id } == listOf(exitNetwork.id)
                }
            }

            try {
                service.onStartListening()
                liveController.startService(listOf(exitNetwork))
                val expectedExitSubtitle = app.getString(R.string.tile_subtitle_exit_node, "tokyo-gw")
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.state == Tile.STATE_ACTIVE &&
                        service.qsTile.label == "home" &&
                        service.qsTile.subtitle == expectedExitSubtitle
                }
                assertEquals(
                    app.getString(R.string.tile_cd_network_summary, "home", expectedExitSubtitle),
                    service.qsTile.contentDescription,
                )

                liveController.stopServiceAndAwait()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.state == Tile.STATE_INACTIVE &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                }
                assertEquals("home", service.qsTile.label)
                assertEquals(
                    app.getString(
                        R.string.tile_cd_network_summary,
                        "home",
                        app.getString(R.string.tile_subtitle_inactive),
                    ),
                    service.qsTile.contentDescription,
                )
            } finally {
                service.onStopListening()
                liveController.shutdown()
                liveEngine.shutdown()
                app.container.networksRepository.delete(exitNetwork.id)
                app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun offlineStateAndBlankNetworkNameFallbackRenderExpectedTileFields() =
        runBlocking {
            val blankNameNetwork =
                SavedNetwork(
                    id = "tile-blank-net",
                    enabled = true,
                    config = NetworkConfig(networkName = "   "),
                )
            app.container.networksRepository.save(enabledNetwork.copy(enabled = false))
            app.container.networksRepository.save(blankNameNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks.first { list ->
                    list.filter { it.enabled }.map { it.id } == listOf(blankNameNetwork.id)
                }
            }

            try {
                service.onStartListening()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive) &&
                        service.qsTile.label == app.getString(R.string.tile_label)
                }
                assertEquals(app.getString(R.string.tile_label), service.qsTile.label)
                assertEquals(
                    app.getString(
                        R.string.tile_cd_summary,
                        app.getString(R.string.tile_label),
                        app.getString(R.string.tile_subtitle_inactive),
                    ),
                    service.qsTile.contentDescription,
                )

                // Restore named network and verify Offline lifecycle state via persistent system restart while offline
                app.container.networksRepository.delete(blankNameNetwork.id)
                app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
                withTimeout(5_000) {
                    app.container.networksRepository.networks.first { list ->
                        list.filter { it.enabled }.map { it.id } == listOf(enabledNetwork.id)
                    }
                }
                val (offlineEngine, offlineController) =
                    createLiveController(
                        enableVpn = false,
                        networks = listOf(enabledNetwork),
                        physicalOnline = false,
                        infosProvider = { "{}" },
                    )
                replaceVpnController(app.container, offlineController)
                service.onStopListening()
                service.onStartListening()
                try {
                    val recovered = offlineController.recoverFromSystemRestart(isAlwaysOnVpn = true)
                    assertTrue(recovered)
                    awaitCondition {
                        ShadowLooper.idleMainLooper()
                        service.qsTile.state == Tile.STATE_INACTIVE &&
                            service.qsTile.subtitle == app.getString(R.string.tile_subtitle_offline)
                    }
                    assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
                    assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
                    assertEquals(
                        app.getString(
                            R.string.tile_cd_network_summary,
                            enabledNetwork.config.networkName,
                            app.getString(R.string.tile_subtitle_offline),
                        ),
                        service.qsTile.contentDescription,
                    )

                    // Tapping while Offline must still stop the service
                    shadowTileService.setLocked(false)
                    service.onClick()
                    awaitCondition {
                        ShadowLooper.idleMainLooper()
                        !offlineController.serviceRunning.value &&
                            service.qsTile.state == Tile.STATE_INACTIVE &&
                            service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                    }
                    assertFalse(offlineController.serviceRunning.value)
                } finally {
                    offlineController.shutdown()
                    offlineEngine.shutdown()
                }
            } finally {
                service.onStopListening()
                app.container.networksRepository.delete(blankNameNetwork.id)
                app.container.networksRepository.save(enabledNetwork.copy(enabled = true))
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun resolveQuickTileViewStateFallsBackToEnabledSavedNetworksWhileStarting() {
        val startingBeforeConfigs =
            resolveQuickTileViewState(
                runtime =
                    TileRuntimeContext(
                        lifecycleState = ServiceLifecycleState.Starting,
                        activeNetworkNames = emptyList(),
                        activeExitNodeLabel = "stale-exit",
                    ),
                savedNetworks = listOf(enabledNetwork),
            )
        assertFalse(startingBeforeConfigs.active)
        assertEquals(QuickTileStatus.STARTING, startingBeforeConfigs.status)
        assertEquals(1, startingBeforeConfigs.networkCount)
        assertEquals(enabledNetwork.config.networkName, startingBeforeConfigs.singleNetworkName)
        assertNull(startingBeforeConfigs.exitNodeLabel)
    }

    @Test
    fun resolveQuickTileViewStateMapsSleepingAndOfflineAsInactive() {
        val sleepingState =
            resolveQuickTileViewState(
                runtime =
                    TileRuntimeContext(
                        lifecycleState = ServiceLifecycleState.Running,
                        isSleeping = true,
                        activeNetworkNames = emptyList(),
                        activeExitNodeLabel = "stale-exit",
                    ),
                savedNetworks = listOf(enabledNetwork),
            )
        assertFalse(sleepingState.active)
        assertEquals(QuickTileStatus.SLEEPING, sleepingState.status)
        assertEquals(1, sleepingState.networkCount)
        assertEquals(enabledNetwork.config.networkName, sleepingState.singleNetworkName)
        assertNull(sleepingState.exitNodeLabel)

        val offlineState =
            resolveQuickTileViewState(
                runtime =
                    TileRuntimeContext(
                        lifecycleState = ServiceLifecycleState.Offline,
                        activeNetworkNames = listOf(enabledNetwork.config.networkName),
                        activeExitNodeLabel = "stale-exit",
                    ),
                savedNetworks = listOf(enabledNetwork),
            )
        assertFalse(offlineState.active)
        assertEquals(QuickTileStatus.OFFLINE, offlineState.status)
        assertEquals(1, offlineState.networkCount)
        assertEquals(enabledNetwork.config.networkName, offlineState.singleNetworkName)
        assertNull(offlineState.exitNodeLabel)
    }

    @Test
    fun sleepingStateRendersInactiveWithSleepingSubtitleAndTapStopsService() =
        runBlocking {
            val localAddr = ClashRouteGenerator.parseIpv4("10.144.144.2")!!
            val runningJson =
                """
                {
                  "map": {
                    "${enabledNetwork.id}": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()
            var screenInteractive = true
            val settingsFlow =
                MutableStateFlow(
                    AppSettings(
                        enableVpn = false,
                        idleSleepMinutes = 1,
                    ),
                )
            val networksFlow = MutableStateFlow(listOf(enabledNetwork))
            val sleepEngine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge =
                        object : NativeEngineBridge {
                            override fun runNetworkInstance(config: String): Int = 0

                            override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                            override fun collectNetworkInfos(maxLength: Int): String = runningJson

                            override fun getLastError(): String? = null
                        },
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

                    override fun isScreenInteractive(): Boolean = screenInteractive

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
                }
            val sleepMonitor =
                object : ScreenSleepController {
                    override var isStarted: Boolean = false
                        private set
                    override val screenInteractive: Boolean
                        get() = screenInteractive

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = screenInteractive,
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
            val sleepController =
                VpnController(
                    context = app,
                    engine = sleepEngine,
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = ioDispatcher,
                    connectivityBridge = connectivityBridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                )
            replaceVpnController(app.container, sleepController)

            try {
                service.onStartListening()
                sleepController.startService(listOf(enabledNetwork))
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    service.qsTile.state == Tile.STATE_ACTIVE &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_active)
                }

                // Transition into idle sleep and verify tile becomes INACTIVE with Sleeping subtitle
                screenInteractive = false
                ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
                sleepController.enterSleep()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    sleepController.isSleeping.value &&
                        service.qsTile.state == Tile.STATE_INACTIVE &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_sleeping)
                }
                assertTrue(sleepController.serviceRunning.value)
                assertTrue(sleepController.isSleeping.value)
                assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
                assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
                assertEquals(app.getString(R.string.tile_subtitle_sleeping), service.qsTile.subtitle)
                assertEquals(
                    app.getString(
                        R.string.tile_cd_network_summary,
                        enabledNetwork.config.networkName,
                        app.getString(R.string.tile_subtitle_sleeping),
                    ),
                    service.qsTile.contentDescription,
                )

                // Tapping while sleeping must stop the service
                shadowTileService.setLocked(false)
                service.onClick()
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    !sleepController.serviceRunning.value &&
                        !sleepController.isSleeping.value &&
                        service.qsTile.state == Tile.STATE_INACTIVE &&
                        service.qsTile.subtitle == app.getString(R.string.tile_subtitle_inactive)
                }
                assertFalse(sleepController.serviceRunning.value)
                assertFalse(sleepController.isSleeping.value)
            } finally {
                service.onStopListening()
                sleepController.shutdown()
                sleepEngine.shutdown()
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun clickShowsImmediateStartingSubtitleWithoutActiveListening() =
        runBlocking {
            shadowTileService.setLocked(false)
            service.onClick()

            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.tile_subtitle_starting)
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
            assertEquals(app.getString(R.string.tile_subtitle_starting), service.qsTile.subtitle)
        }

    @Test
    @Config(sdk = [24], shadows = [ControllableShadowTileService::class])
    fun preAndroid10OmitsSubtitleWhileUpdatingLabelAndContentDescription() =
        runBlocking {
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.label == enabledNetwork.config.networkName
            }
            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals(enabledNetwork.config.networkName, service.qsTile.label)
            assertEquals(
                app.getString(
                    R.string.tile_cd_network_summary,
                    enabledNetwork.config.networkName,
                    app.getString(R.string.tile_subtitle_inactive),
                ),
                service.qsTile.contentDescription,
            )
            service.onStopListening()
        }

    private fun createLiveController(
        enableVpn: Boolean,
        networks: List<SavedNetwork>,
        physicalOnline: Boolean = true,
        infosProvider: () -> String,
    ): Pair<EasyTierEngine, VpnController> {
        val settingsFlow = MutableStateFlow(AppSettings(enableVpn = enableVpn))
        val networksFlow = MutableStateFlow(networks)
        val engine =
            EasyTierEngine(
                appContext = app,
                nativeBridge =
                    object : NativeEngineBridge {
                        override fun runNetworkInstance(config: String): Int = 0

                        override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                        override fun collectNetworkInfos(maxLength: Int): String = infosProvider()

                        override fun getLastError(): String? = null
                    },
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
                        hasPhysicalNetwork = physicalOnline,
                        hasValidatedInternet = physicalOnline,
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
        val controller =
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
            )
        return engine to controller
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
