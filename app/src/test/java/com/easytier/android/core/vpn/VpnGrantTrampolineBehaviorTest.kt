package com.easytier.android.core.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import com.easytier.android.ACTION_OPEN_DIAGNOSTIC_LOGS
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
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
class VpnGrantTrampolineBehaviorTest {
    private lateinit var app: EasyTierApp
    private lateinit var originalController: VpnController
    private var activeTestController: VpnController? = null
    private var activeTestEngine: EasyTierEngine? = null
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "trampoline-behavior-test-io")
        }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val startEngineCount = AtomicInteger(0)

    private val enabledNetwork =
        SavedNetwork(
            id = "trampoline-behavior-net",
            enabled = true,
            config = NetworkConfig(networkName = "behavior-net"),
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
            withTimeout(5_000) {
                container.networksRepository.networks.first { list ->
                    list.size == 1 && list.first().id == enabledNetwork.id && list.first().enabled
                }
            }
            Unit
        }

    @After
    fun tearDown() =
        runBlocking {
            ShadowVpnService.setPrepareResult(null)
            ShadowToast.reset()
            for (existing in app.container.networksRepository.getAll()) {
                app.container.networksRepository.delete(existing.id)
            }
            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { it.isEmpty() }
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            ShadowLooper.idleMainLooper()
            activeTestController?.shutdown()
            activeTestController = null
            activeTestEngine?.shutdown()
            activeTestEngine = null
            replaceVpnController(app.container, originalController)
            ioExecutor.shutdownNow()
            Unit
        }

    @Test
    fun failureAlertRetryInProxyOnlyModeBypassesVpnPrepareAndStartsServiceDirectly() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            app.container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { !it.enableVpn }
            }
            // Even when VpnService.prepare would require consent, proxy-only mode must bypass it
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent = VpnGrantTrampolineActivity.createIntent(app, openLogsOnFailure = true)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing && testController.serviceRunning.value && startEngineCount.get() == 1
                }
                assertNull(
                    "Proxy-only failure alert retry must not invoke VpnService.prepare consent",
                    shadowActivity.nextStartedActivityForResult,
                )
                assertNull(
                    "Successful retry must not launch MainActivity logs fallback",
                    shadowActivity.nextStartedActivity,
                )
                assertTrue(testController.serviceRunning.value)
                assertEquals(1, startEngineCount.get())
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun failureAlertRetryInVpnModePromptsForVpnConsentWhenPermissionMissing() =
        runBlocking {
            val testController = createTestController(enableVpn = true)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            val prepareIntent = Intent("com.easytier.test.VPN_PREPARE")
            ShadowVpnService.setPrepareResult(prepareIntent)

            val intent = VpnGrantTrampolineActivity.createIntent(app, openLogsOnFailure = true)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    shadowActivity.peekNextStartedActivityForResult() != null
                }
                val startedForResult = shadowActivity.nextStartedActivityForResult
                assertNotNull("VPN mode retry must launch VpnService.prepare consent", startedForResult)
                assertEquals(prepareIntent.action, startedForResult.intent.action)
                assertEquals(0, startEngineCount.get())
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun failedAlertRetryShowsErrorToastAndOpensDiagnosticLogsBeforeFinishing() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            // No enabled networks causes VpnController.startService(targets) to return Result.failure(...)
            app.container.networksRepository.delete(enabledNetwork.id)
            app.container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { it.isEmpty() }
                app.container.settingsRepository.settings
                    .first { !it.enableVpn }
            }

            val intent = VpnGrantTrampolineActivity.createIntent(app, openLogsOnFailure = true)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing
                }
                assertEquals(
                    app.getString(com.easytier.android.R.string.error_no_enabled_networks),
                    ShadowToast.getTextOfLatestToast(),
                )
                val nextActivity = shadowActivity.nextStartedActivity
                assertNotNull("Failed alert retry must open MainActivity on settings/logs", nextActivity)
                assertEquals(MainActivity::class.java.name, nextActivity!!.component?.className)
                assertEquals(ACTION_OPEN_DIAGNOSTIC_LOGS, nextActivity.action)
            } finally {
                controller.pause().stop().destroy()
            }
        }

    @Test
    fun failedNonAlertRetryShowsToastWithoutOpeningDiagnosticLogs() =
        runBlocking {
            val testController = createTestController(enableVpn = false)
            activeTestController = testController
            replaceVpnController(app.container, testController)

            app.container.networksRepository.delete(enabledNetwork.id)
            app.container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { it.isEmpty() }
                app.container.settingsRepository.settings
                    .first { !it.enableVpn }
            }

            val intent = VpnGrantTrampolineActivity.createIntent(app, openLogsOnFailure = false)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)
            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing
                }
                assertEquals(
                    app.getString(com.easytier.android.R.string.error_no_enabled_networks),
                    ShadowToast.getTextOfLatestToast(),
                )
                assertNull(
                    "Non-alert retry (e.g. widget/tile/shortcut) must not open DiagnosticLogsScreen",
                    shadowActivity.nextStartedActivity,
                )
            } finally {
                controller.pause().stop().destroy()
            }
        }

    private fun createTestController(
        enableVpn: Boolean,
        startEngineResult: Result<Unit> = Result.success(Unit),
    ): VpnController {
        val fakeBridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun getLastError(): String? = null
            }
        val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = ioDispatcher)
        activeTestEngine = engine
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
        return VpnController(
            context = app,
            engine = engine,
            settingsFlow = MutableStateFlow(AppSettings(enableVpn = enableVpn)),
            networksFlow = MutableStateFlow(listOf(enabledNetwork)),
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
