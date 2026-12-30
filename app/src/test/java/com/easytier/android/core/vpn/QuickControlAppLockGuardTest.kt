package com.easytier.android.core.vpn

import android.app.KeyguardManager
import android.content.Intent
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.ui.widget.AppWidgetActionDependencies
import com.easytier.android.ui.widget.WidgetActionHandler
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickControlAppLockGuardTest {
    private lateinit var app: EasyTierApp
    private lateinit var originalController: VpnController
    private var activeTestController: VpnController? = null
    private var activeTestEngine: EasyTierEngine? = null
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "quick-control-lock-guard-test-io")
        }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val startEngineCount = AtomicInteger(0)

    private val enabledNetwork =
        SavedNetwork(
            id = "lock-guard-enabled-net",
            enabled = true,
            config = NetworkConfig(networkName = "enabled-net"),
        )
    private val disabledNetwork =
        SavedNetwork(
            id = "lock-guard-disabled-net",
            enabled = false,
            config = NetworkConfig(networkName = "disabled-net"),
        )

    @Before
    fun setUp() =
        runBlocking {
            ShadowToast.reset()
            ShadowVpnService.setPrepareResult(null)
            startEngineCount.set(0)
            app = RuntimeEnvironment.getApplication() as EasyTierApp
            val container = app.container
            originalController = container.vpnController

            for (existing in container.networksRepository.getAll()) {
                container.networksRepository.delete(existing.id)
            }
            container.networksRepository.save(enabledNetwork)
            container.networksRepository.save(disabledNetwork)
            withTimeout(5_000) {
                container.networksRepository.networks.first { list ->
                    list.size == 2 &&
                        list.any { it.id == enabledNetwork.id && it.enabled } &&
                        list.any { it.id == disabledNetwork.id && !it.enabled }
                }
            }
            Unit
        }

    @After
    fun tearDown() =
        runBlocking {
            ShadowVpnService.setPrepareResult(null)
            ShadowToast.reset()
            val container = app.container
            container.settingsRepository.setAppLockEnabled(false)
            container.settingsRepository.setLockQuickControls(true)
            container.settingsRepository.setVpnEnabled(true)
            container.appLockManager.onAppLockDisabled()
            for (existing in container.networksRepository.getAll()) {
                container.networksRepository.delete(existing.id)
            }
            withTimeout(5_000) {
                container.networksRepository.networks
                    .first { it.isEmpty() }
                container.settingsRepository.settings
                    .first { !it.appLockEnabled && it.lockQuickControls && it.enableVpn }
            }
            ShadowLooper.idleMainLooper()
            activeTestController?.shutdown()
            activeTestController = null
            activeTestEngine?.shutdown()
            activeTestEngine = null
            replaceVpnController(container, originalController)
            ioExecutor.shutdownNow()
            Unit
        }

    @Test
    fun lockedQuickControlsBlockWidgetGlobalAndNetworkToggles() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            enableLockedQuickControls(enableVpn = false)

            val deps = AppWidgetActionDependencies(app, app)
            val globalMutated = WidgetActionHandler.handleGlobalToggle(deps)
            ShadowLooper.idleMainLooper()

            assertFalse("Locked widget global toggle must return false", globalMutated)
            assertFalse("Locked widget global toggle must not start service", testController.serviceRunning.value)
            assertEquals(0, startEngineCount.get())
            assertEquals(
                app.getString(R.string.security_quick_control_locked_toast),
                ShadowToast.getTextOfLatestToast(),
            )
            val globalLaunchIntent = shadowOf(app).nextStartedActivity
            assertNotNull("Locked widget global toggle must launch MainActivity", globalLaunchIntent)
            assertEquals(MainActivity::class.java.name, globalLaunchIntent.component?.className)
            assertEquals(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                globalLaunchIntent.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )

            ShadowToast.reset()
            val netMutated = WidgetActionHandler.handleNetworkToggle(deps, disabledNetwork.id)
            ShadowLooper.idleMainLooper()

            assertFalse("Locked widget network toggle must return false", netMutated)
            assertFalse(
                "Locked widget network toggle must leave SavedNetwork.enabled unchanged",
                app.container.networksRepository
                    .get(disabledNetwork.id)!!
                    .enabled,
            )
            assertEquals(0, startEngineCount.get())
            assertEquals(
                app.getString(R.string.security_quick_control_locked_toast),
                ShadowToast.getTextOfLatestToast(),
            )
            val netLaunchIntent = shadowOf(app).nextStartedActivity
            assertNotNull("Locked widget network toggle must launch MainActivity", netLaunchIntent)
            assertEquals(MainActivity::class.java.name, netLaunchIntent.component?.className)
        }

    @Test
    fun lockedQuickControlsBlockShortcutDisconnectWithoutStoppingActiveService() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            val startResult = testController.startService(listOf(enabledNetwork))
            assertTrue(startResult.isSuccess)
            awaitCondition { testController.serviceRunning.value }

            enableLockedQuickControls(enableVpn = false)

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java)
                    .setAction(VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing
                }
                assertTrue(
                    "Locked shortcut disconnect must not stop active VpnController",
                    testController.serviceRunning.value,
                )
                assertEquals(
                    app.getString(R.string.security_quick_control_locked_toast),
                    ShadowToast.getTextOfLatestToast(),
                )
                val nextActivity = shadowActivity.nextStartedActivity
                assertNotNull("Locked shortcut disconnect must launch MainActivity", nextActivity)
                assertEquals(MainActivity::class.java.name, nextActivity!!.component?.className)
                assertEquals(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    nextActivity.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun lockedQuickControlsBlockShortcutConnectWithoutStartingServiceOrRequestingPermission() =
        runBlocking {
            val testController = createTestController(enableVpn = true)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            enableLockedQuickControls(enableVpn = true)
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java)
                    .setAction(VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing
                }
                assertFalse(
                    "Locked shortcut connect must not start stopped VpnController",
                    testController.serviceRunning.value,
                )
                assertEquals(0, startEngineCount.get())
                assertEquals(
                    app.getString(R.string.security_quick_control_locked_toast),
                    ShadowToast.getTextOfLatestToast(),
                )
                val nextActivity = shadowActivity.nextStartedActivity
                assertNotNull("Locked shortcut connect must launch MainActivity", nextActivity)
                assertEquals(MainActivity::class.java.name, nextActivity!!.component?.className)
                assertEquals(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    nextActivity.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
                val firstForResult = shadowActivity.nextStartedActivityForResult
                assertNotNull(firstForResult)
                assertEquals(MainActivity::class.java.name, firstForResult.intent.component?.className)
                assertEquals(-1, firstForResult.requestCode)
                assertNull(
                    "Locked shortcut connect must not launch VpnService.prepare",
                    shadowActivity.nextStartedActivityForResult,
                )
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun nonShortcutTrampolineCallerIsNotBlockedWhenQuickControlsLocked() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            enableLockedQuickControls(enableVpn = false)

            val intent = VpnGrantTrampolineActivity.createIntent(app)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing && testController.serviceRunning.value && startEngineCount.get() == 1
                }
                assertTrue(testController.serviceRunning.value)
                assertEquals(1, startEngineCount.get())
                assertNull(shadowActivity.nextStartedActivity)
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun unlockedSessionAllowsShortcutConnectAndDisconnect() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            enableLockedQuickControls(enableVpn = false)
            app.container.appLockManager.onUnlocked()

            val connectIntent =
                Intent(app, VpnGrantTrampolineActivity::class.java)
                    .setAction(VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT)
            val connectController = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, connectIntent).setup()
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    connectController.get().isFinishing && testController.serviceRunning.value
                }
                assertTrue(testController.serviceRunning.value)
                assertEquals(1, startEngineCount.get())
            } finally {
                connectController.pause().stop().destroy()
            }

            val disconnectIntent =
                Intent(app, VpnGrantTrampolineActivity::class.java)
                    .setAction(VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT)
            val disconnectController =
                Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, disconnectIntent).setup()
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    disconnectController.get().isFinishing && !testController.serviceRunning.value
                }
                assertFalse(testController.serviceRunning.value)
                assertEquals(
                    app.getString(R.string.shortcut_disconnecting),
                    ShadowToast.getTextOfLatestToast(),
                )
            } finally {
                disconnectController.pause().stop().destroy()
            }
        }

    private suspend fun enableLockedQuickControls(enableVpn: Boolean) {
        val container = app.container
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        container.settingsRepository.setVpnEnabled(enableVpn)
        container.settingsRepository.setAppLockEnabled(true)
        container.settingsRepository.setLockQuickControls(true)
        val settings =
            withTimeout(5_000) {
                container.settingsRepository.settings.first {
                    it.enableVpn == enableVpn && it.appLockEnabled && it.lockQuickControls
                }
            }
        container.appLockManager.lockNow()
        assertTrue(container.appLockManager.shouldBlockQuickControl(settings))
    }

    private fun createTestController(
        enableVpn: Boolean,
        startEngineResult: Result<Unit> = Result.success(Unit),
    ): VpnController {
        val engine = EasyTierEngine(appContext = app, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = ioDispatcher)
        activeTestEngine = engine
        val connectivityBridge = FakeConnectivitySystemBridge()
        val sleepMonitor = FakeScreenSleepMonitor()
        val serviceActions = FakeVpnServiceActions()
        return VpnController(
            context = app,
            engine = engine,
            settingsFlow = MutableStateFlow(AppSettings(enableVpn = enableVpn)),
            networksFlow = MutableStateFlow(listOf(enabledNetwork, disabledNetwork)),
            setServiceDesiredRunning = {},
            ioDispatcher = ioDispatcher,
            connectivityBridge = connectivityBridge,
            sleepMonitorFactory = { _, _ -> sleepMonitor },
            serviceActions = serviceActions,
            startEngineInstance = { _, _ ->
                startEngineCount.incrementAndGet()
                startEngineResult
            },
            stopEngineInstance = {},
            stopAllEngineInstances = {},
        )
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
