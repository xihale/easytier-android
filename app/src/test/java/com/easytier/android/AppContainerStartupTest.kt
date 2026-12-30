package com.easytier.android

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import android.os.StrictMode
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.vpn.AutoTunnelService
import com.easytier.android.core.vpn.ControllableShadowTileService
import com.easytier.android.core.vpn.FakeConnectivitySystemBridge
import com.easytier.android.core.vpn.FakeMulticastLockHandle
import com.easytier.android.core.vpn.FakeNativeEngineBridge
import com.easytier.android.core.vpn.FakeScreenSleepMonitor
import com.easytier.android.core.vpn.FakeVpnServiceActions
import com.easytier.android.core.vpn.PackageReplacedReceiver
import com.easytier.android.core.vpn.QuickSettingsTileService
import com.easytier.android.core.vpn.VpnController
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControllableShadowTileService::class])
class AppContainerStartupTest {
    @Test
    fun appContainerConstructorDoesNotInitializeChildServicesOrTouchSharedPreferences() {
        val baseApp = RuntimeEnvironment.getApplication()
        val mainThreadPrefsReads = AtomicInteger(0)
        val trackedApp =
            object : Application() {
                override fun getApplicationContext(): Context = TrackingSharedPrefsContext(baseApp, mainThreadPrefsReads)
            }

        val container = AppContainer(trackedApp)

        assertEquals(0, mainThreadPrefsReads.get())
        assertFalse(container.isDiagnosticLogStoreInitialized)
        assertFalse(container.isSettingsRepositoryInitialized)
        assertFalse(container.isNetworksRepositoryInitialized)
        assertFalse(container.isEngineInitialized)
        assertFalse(container.isVpnControllerInitialized)
        assertFalse(container.isAutomationIntentHandlerInitialized)
        assertFalse(container.isUpdateCheckerInitialized)
        assertFalse(container.isApkUpdaterInitialized)
        assertFalse(container.isSecretRedactionCollectorStarted)
    }

    @Test
    fun accessingUpdateCheckerInitializesOnlySettingsRepositoryAndUpdateChecker() {
        val app = RuntimeEnvironment.getApplication()
        val container = AppContainer(app)

        container.updateChecker

        assertTrue(container.isSettingsRepositoryInitialized)
        assertTrue(container.isUpdateCheckerInitialized)
        assertFalse(container.isDiagnosticLogStoreInitialized)
        assertFalse(container.isNetworksRepositoryInitialized)
        assertFalse(container.isEngineInitialized)
        assertFalse(container.isVpnControllerInitialized)
        assertFalse(container.isAutomationIntentHandlerInitialized)
        assertFalse(container.isApkUpdaterInitialized)
        assertFalse(container.isSecretRedactionCollectorStarted)
    }

    @Test
    fun secretRedactionCollectorStartsLazilyAndScrubsSavedNetworkSecrets() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val container = AppContainer(app)
            val secret = "lazy-secret-token-987654"
            val network =
                SavedNetwork(
                    id = "lazy-redact-net",
                    enabled = true,
                    config =
                        NetworkConfig(
                            networkName = "redact-net",
                            networkSecret = secret,
                        ),
                )

            assertFalse(container.isSecretRedactionCollectorStarted)
            container.networksRepository.save(network)
            assertTrue(container.isSecretRedactionCollectorStarted)

            val store = container.diagnosticLogStore
            withTimeout(5_000) {
                while (true) {
                    store.append(DiagnosticLogLevel.INFO, "Test", "connecting with $secret")
                    val latest =
                        store.entries.value
                            .lastOrNull()
                            ?.message
                            .orEmpty()
                    if (!latest.contains(secret)) break
                    delay(20)
                }
            }
            val latestEntry = store.entries.value.last()
            assertFalse(latestEntry.message.contains(secret))
            container.networksRepository.delete(network.id)
        }

    @Test
    fun easyTierAppOnCreateDefersContainerAndGuardsUninitializedStopAndTerminate() {
        val freshApp = EasyTierApp()
        val baseApp = RuntimeEnvironment.getApplication()
        val attachMethod = android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        attachMethod.invoke(freshApp, baseApp)

        freshApp.onCreate()

        // Immediately after onCreate(), updateChecker is deferred and container is untouched
        assertFalse(freshApp.isContainerInitialized)

        // Dispatching onActivityStopped without prior engine initialization must not initialize container or engine
        val dummyActivity = Activity()
        val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
        callbacksField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val callbacks = callbacksField.get(freshApp) as List<Application.ActivityLifecycleCallbacks>
        callbacks.forEach { it.onActivityStopped(dummyActivity) }

        assertFalse(freshApp.isContainerInitialized)

        // onTerminate() must not initialize container or vpnController if never initialized
        freshApp.onTerminate()
        assertFalse(freshApp.isContainerInitialized)
    }

    @Test
    fun mainActivityOnCreateReachesSetContentWithoutStrictModeDiskReads() {
        val app = RuntimeEnvironment.getApplication() as EasyTierApp
        SettingsRepository.clearBootThemeCacheForTest()
        app
            .getSharedPreferences(SettingsRepository.BOOT_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(SettingsRepository.BOOT_THEME_KEY, "dark")
            .commit()
        SettingsRepository.preloadBootTheme(app)

        val previousPolicy = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy
                .Builder()
                .detectDiskReads()
                .penaltyDeath()
                .build(),
        )
        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java).create()
            assertTrue(app.container.isSettingsRepositoryInitialized)
            assertFalse(app.container.isUpdateCheckerInitialized)
            assertFalse(app.container.isApkUpdaterInitialized)
            controller.destroy()
        } finally {
            StrictMode.setThreadPolicy(previousPolicy)
        }
    }

    @Test
    fun quickSettingsTileColdStartDoesNotAccessContainerSynchronouslyOnMainThread(): Unit =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication() as EasyTierApp
            val attachMethod = android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val tileService = Robolectric.buildService(QuickSettingsTileService::class.java).create().get()
            // Point the service's base context to freshApp so applicationContext returns freshApp
            val baseField = ContextWrapper::class.java.getDeclaredField("mBase")
            baseField.isAccessible = true
            baseField.set(tileService, freshApp)
            val shadowTile = Shadow.extract<ControllableShadowTileService>(tileService)
            shadowTile.setLocked(false)

            assertFalse(freshApp.isContainerInitialized)

            tileService.onStartListening()
            // Main-thread call returned without synchronously initializing container on main thread
            // (background coroutine may initialize it asynchronously; verify no main-thread block)
            tileService.onStopListening()

            // Also test cold onClick() on a second fresh app instance
            val clickApp = EasyTierApp()
            attachMethod.invoke(clickApp, baseApp)
            clickApp.onCreate()
            baseField.set(tileService, clickApp)
            assertFalse(clickApp.isContainerInitialized)

            // Lock tile so unlockAndRun executes callback synchronously when unlocked;
            // verify handleToggleClick delegates container access to applicationScope.
            val mainThreadContainerAccesses = AtomicInteger(0)
            val mainThread = Looper.getMainLooper().thread
            val guardedApp = EasyTierApp()
            attachMethod.invoke(guardedApp, baseApp)
            guardedApp.onCreate()
            val containerLazyField = EasyTierApp::class.java.getDeclaredField("containerLazy")
            containerLazyField.isAccessible = true
            containerLazyField.set(
                guardedApp,
                lazy(LazyThreadSafetyMode.PUBLICATION) {
                    if (Thread.currentThread() == mainThread) {
                        mainThreadContainerAccesses.incrementAndGet()
                    }
                    AppContainer(guardedApp)
                },
            )
            baseField.set(tileService, guardedApp)

            tileService.onStartListening()
            tileService.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            tileService.onStopListening()

            // Await background coroutine cancellation before draining the main looper so no
            // in-flight Toast/update runnable can be posted after this test finishes.
            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            clickApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            guardedApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            shadowOf(Looper.getMainLooper()).idle()

            baseApp.container.settingsRepository.setQuickTileAdded(false)
            withTimeout(5_000) {
                baseApp.container.settingsRepository.settings
                    .first { !it.quickTileAdded }
            }

            assertEquals(0, mainThreadContainerAccesses.get())
        }

    @Test
    fun headlessOnCreateLeavesContainerAndUpdateCheckerUninitializedAfterAutoUpdateDelay() =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)

            freshApp.onCreate()
            delay(EasyTierApp.AUTO_UPDATE_CHECK_DELAY_MS + 150L)

            assertFalse(freshApp.isContainerInitialized)

            // Non-MainActivity (e.g. transparent trampoline) must not trigger MainActivity-gated auto update check
            freshApp.autoUpdateCheckDelayMs = 50L
            val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
            callbacksField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val callbacks = callbacksField.get(freshApp) as List<Application.ActivityLifecycleCallbacks>
            val trampolineLikeActivity = Activity()
            callbacks.forEach {
                it.onActivityPreCreated(trampolineLikeActivity, null)
                it.onActivityCreated(trampolineLikeActivity, null)
                it.onActivityStarted(trampolineLikeActivity)
            }
            delay(200L)
            assertFalse(freshApp.container.isUpdateCheckerInitialized)
            callbacks.forEach { it.onActivityStopped(trampolineLikeActivity) }
            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            freshApp.onTerminate()
        }

    @Test
    fun mainActivityStartupPreloadsBootThemeWithoutStrictModeReadsAndRunsAutoUpdateCheck(): Unit =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as EasyTierApp
            SettingsRepository.clearBootThemeCacheForTest()
            app
                .getSharedPreferences(SettingsRepository.BOOT_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(SettingsRepository.BOOT_THEME_KEY, "dark")
                .commit()

            // Verify EasyTierApp's MainActivity lifecycle callback preloads boot theme off the main thread
            val preloadApp = EasyTierApp()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(preloadApp, app)
            preloadApp.onCreate()
            val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
            callbacksField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val preloadCallbacks = callbacksField.get(preloadApp) as List<Application.ActivityLifecycleCallbacks>
            val fakeMainActivity = MainActivity()
            preloadCallbacks.forEach { it.onActivityPreCreated(fakeMainActivity, null) }
            val cachedThemeField = SettingsRepository::class.java.getDeclaredField("cachedBootThemeMode")
            cachedThemeField.isAccessible = true
            withTimeout(5_000) {
                while (cachedThemeField.get(null) != "dark") {
                    delay(10)
                }
            }
            assertEquals("dark", cachedThemeField.get(null))
            assertFalse(preloadApp.isContainerInitialized)
            preloadApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()

            app.autoUpdateCheckDelayMs = 100L
            val previousPolicy = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectDiskReads()
                    .penaltyDeath()
                    .build(),
            )
            val controller =
                try {
                    Robolectric.buildActivity(MainActivity::class.java).create()
                } finally {
                    StrictMode.setThreadPolicy(previousPolicy)
                }

            assertFalse(app.container.isUpdateCheckerInitialized)
            controller.start()
            withTimeout(5_000) {
                while (!app.container.isUpdateCheckerInitialized) {
                    delay(10)
                }
            }
            assertTrue(app.container.isUpdateCheckerInitialized)
            controller.stop().destroy()
        }

    @Test
    fun mainActivityStopBeforeAutoUpdateDelayCancelsAndResetsForNextForegroundOpen(): Unit =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as EasyTierApp

            val controller = Robolectric.buildActivity(MainActivity::class.java).create()
            app.autoUpdateCheckDelayMs = 500L
            controller.start()
            assertFalse(app.container.isUpdateCheckerInitialized)

            // Stop before delay expires -> pending check should be canceled and guard reset
            controller.stop()
            delay(650L)
            assertFalse(app.container.isUpdateCheckerInitialized)

            // Re-open in foreground -> check should run once delay elapses
            app.autoUpdateCheckDelayMs = 80L
            controller.start()
            withTimeout(5_000) {
                while (!app.container.isUpdateCheckerInitialized) {
                    delay(10)
                }
            }
            assertTrue(app.container.isUpdateCheckerInitialized)
            controller.stop().destroy()
        }

    @Test
    fun autoTunnelServiceIdleMonitoringAndActionsKeepVpnControllerUninitialized(): Unit =
        runBlocking {
            val baseApp = RuntimeEnvironment.getApplication() as EasyTierApp
            baseApp.container.settingsRepository.setAutoTunnelEnabled(true)
            withTimeout(5_000) {
                baseApp.container.settingsRepository.settings
                    .first { it.autoTunnelEnabled }
            }

            val freshApp = EasyTierApp()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()
            val freshAppContext =
                object : ContextWrapper(freshApp) {
                    override fun getApplicationContext(): Context = freshApp
                }

            val serviceController = Robolectric.buildService(AutoTunnelService::class.java).create()
            val service = serviceController.get()
            val baseField = ContextWrapper::class.java.getDeclaredField("mBase")
            baseField.isAccessible = true
            baseField.set(service, freshAppContext)

            val actions = service.createActions(freshApp)
            // stopVpn on an uninitialized container must return early without touching container or vpnController
            actions.stopVpn()
            assertFalse(freshApp.isContainerInitialized)

            try {
                // Start idle monitoring
                service.onStartCommand(Intent(freshAppContext, AutoTunnelService::class.java), 0, 1)
                withTimeout(5_000) {
                    while (!freshApp.isContainerInitialized || !freshApp.container.isSettingsRepositoryInitialized) {
                        delay(10)
                    }
                }
                delay(150L)
                shadowOf(Looper.getMainLooper()).idle()

                assertTrue(freshApp.container.isSettingsRepositoryInitialized)
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)

                // isVpnPermissionNeeded and stopVpn with initialized container must still keep vpnController uninitialized
                actions.isVpnPermissionNeeded()
                actions.stopVpn()

                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                serviceController.destroy()
                baseApp.container.settingsRepository.setAutoTunnelEnabled(false)
                withTimeout(5_000) {
                    baseApp.container.settingsRepository.settings
                        .first { !it.autoTunnelEnabled }
                }
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

    @Test
    fun packageReplacedReceiverWithServiceDesiredRunningFalseKeepsVpnControllerUninitialized(): Unit =
        runBlocking {
            val baseApp = RuntimeEnvironment.getApplication() as EasyTierApp
            baseApp.container.settingsRepository.setServiceDesiredRunning(false)
            withTimeout(5_000) {
                baseApp.container.settingsRepository.settings
                    .first { !it.serviceDesiredRunning }
            }

            val freshApp = EasyTierApp()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()
            assertFalse(freshApp.isContainerInitialized)
            val freshAppContext =
                object : ContextWrapper(freshApp) {
                    override fun getApplicationContext(): Context = freshApp
                }

            val receiver = PackageReplacedReceiver()
            receiver.onReceive(freshAppContext, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            withTimeout(5_000) {
                while (!freshApp.isContainerInitialized || !freshApp.container.isSettingsRepositoryInitialized) {
                    delay(10)
                }
            }
            delay(150L)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(freshApp.container.isSettingsRepositoryInitialized)
            assertFalse(freshApp.container.isVpnControllerInitialized)
            assertFalse(freshApp.container.isEngineInitialized)

            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            shadowOf(Looper.getMainLooper()).idle()
        }

    @Test
    fun mainActivityColdStartSkipsRedundantAppLockForegroundCheckWhileWarmResumeAndPreInitRunIt(): Unit =
        runBlocking {
            val baseApp = RuntimeEnvironment.getApplication() as EasyTierApp
            val keyguardManager = baseApp.getSystemService(KeyguardManager::class.java)
            shadowOf(keyguardManager).setIsDeviceSecure(true)
            baseApp.container.settingsRepository.setAppLockEnabled(true)
            withTimeout(5_000) {
                baseApp.container.settingsRepository.settings
                    .first { it.appLockEnabled }
            }

            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
            callbacksField.isAccessible = true

            val coldApp = EasyTierApp()
            attachMethod.invoke(coldApp, baseApp)
            coldApp.onCreate()
            @Suppress("UNCHECKED_CAST")
            val coldCallbacks = callbacksField.get(coldApp) as List<Application.ActivityLifecycleCallbacks>
            val coldActivity = MainActivity()

            val preInitApp = EasyTierApp()
            attachMethod.invoke(preInitApp, baseApp)
            preInitApp.onCreate()
            @Suppress("UNCHECKED_CAST")
            val preInitCallbacks = callbacksField.get(preInitApp) as List<Application.ActivityLifecycleCallbacks>
            val preInitActivity = MainActivity()

            try {
                // 1. Cold start: onActivityCreated runs before MainActivity.onCreate() initializes appLockManager
                coldCallbacks.forEach { it.onActivityCreated(coldActivity, null) }
                assertTrue(coldApp.container.appLockManager.isLocked.value)

                // Flipping device security before first onActivityStarted proves the redundant onAppForeground() is skipped
                shadowOf(keyguardManager).setIsDeviceSecure(false)
                coldCallbacks.forEach { it.onActivityStarted(coldActivity) }
                assertTrue(coldApp.container.appLockManager.isLocked.value)

                // 2. Warm resume: stop -> start must run onAppForeground() and observe the updated device security
                shadowOf(keyguardManager).setIsDeviceSecure(true)
                coldCallbacks.forEach { it.onActivityStopped(coldActivity) }
                assertTrue(coldApp.container.appLockManager.isLocked.value)
                shadowOf(keyguardManager).setIsDeviceSecure(false)
                coldCallbacks.forEach { it.onActivityStarted(coldActivity) }
                assertFalse(coldApp.container.appLockManager.isLocked.value)
                withTimeout(5_000) {
                    baseApp.container.settingsRepository.settings
                        .first { !it.appLockEnabled }
                }
                coldCallbacks.forEach { it.onActivityStopped(coldActivity) }
                coldCallbacks.forEach { it.onActivityDestroyed(coldActivity) }
                // Drain coldApp's pending auto-disable write (launched on Dispatchers.Default in part 2) before
                // re-enabling, so the re-enable and part 3's fresh-repository boot-cache read observe enabled=true
                // deterministically instead of racing the asynchronous write.
                coldApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()

                // Re-enable appLockEnabled in store after auto-disable from the insecure warm resume check
                shadowOf(keyguardManager).setIsDeviceSecure(true)
                baseApp.container.settingsRepository.setAppLockEnabled(true)
                withTimeout(5_000) {
                    baseApp.container.settingsRepository.settings
                        .first { it.appLockEnabled }
                }

                // 3. Pre-initialized background process: appLockManager exists before MainActivity.onCreate()
                assertTrue(preInitApp.container.appLockManager.isLocked.value)
                shadowOf(keyguardManager).setIsDeviceSecure(false)
                preInitCallbacks.forEach { it.onActivityCreated(preInitActivity, null) }
                preInitCallbacks.forEach { it.onActivityStarted(preInitActivity) }
                assertFalse(preInitApp.container.appLockManager.isLocked.value)
                preInitCallbacks.forEach { it.onActivityStopped(preInitActivity) }
                preInitCallbacks.forEach { it.onActivityDestroyed(preInitActivity) }
            } finally {
                coldApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                preInitApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                shadowOf(keyguardManager).setIsDeviceSecure(false)
                baseApp.container.settingsRepository.setAppLockEnabled(false)
                withTimeout(5_000) {
                    baseApp.container.settingsRepository.settings
                        .first { !it.appLockEnabled }
                }
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

    @Test
    fun nonMainActivityOnActivityStartedLeavesContainerEngineAndVpnControllerUninitialized() =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val callbacks = activityLifecycleCallbacksOf(freshApp)
            val trampolineActivity = Activity()

            callbacks.forEach { it.onActivityStarted(trampolineActivity) }

            assertTrue(freshApp.isAppInForeground)
            assertFalse(freshApp.isContainerInitialized)

            // Even after container itself is initialized (e.g. to read settings), a 0->1 non-MainActivity start
            // must not eagerly initialize engine, vpnController, appLockManager, or secretRedactionCollector.
            callbacks.forEach { it.onActivityStopped(trampolineActivity) }
            assertFalse(freshApp.isAppInForeground)
            assertFalse(freshApp.isContainerInitialized)

            freshApp.container
            assertTrue(freshApp.isContainerInitialized)
            callbacks.forEach { it.onActivityStarted(trampolineActivity) }

            assertFalse(freshApp.container.isEngineInitialized)
            assertFalse(freshApp.container.isVpnControllerInitialized)
            assertFalse(freshApp.container.isAppLockManagerInitialized)
            assertFalse(freshApp.container.isSecretRedactionCollectorStarted)

            callbacks.forEach { it.onActivityStopped(trampolineActivity) }
            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            freshApp.onTerminate()
        }

    @Test
    fun lockedMainActivityStartLeavesEngineAndVpnControllerUninitializedUntilUnlock(): Unit =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as EasyTierApp
            val keyguardManager = app.getSystemService(KeyguardManager::class.java)
            shadowOf(keyguardManager).setIsDeviceSecure(true)
            app.container.settingsRepository.setAppLockEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.appLockEnabled }
            }

            val containerLazyField = EasyTierApp::class.java.getDeclaredField("containerLazy")
            containerLazyField.isAccessible = true
            val originalContainerLazy = containerLazyField.get(app)
            containerLazyField.set(app, lazy(LazyThreadSafetyMode.PUBLICATION) { AppContainer(app) })

            try {
                val controller =
                    Robolectric
                        .buildActivity(MainActivity::class.java)
                        .create()
                        .start()
                        .resume()
                shadowOf(Looper.getMainLooper()).idle()
                try {
                    assertTrue(app.container.isAppLockManagerInitialized)
                    assertTrue(app.container.appLockManager.isLocked.value)
                    assertFalse(app.container.isEngineInitialized)
                    assertFalse(app.container.isVpnControllerInitialized)
                    assertFalse(app.container.isSecretRedactionCollectorStarted)
                } finally {
                    controller.pause().stop().destroy()
                }
            } finally {
                containerLazyField.set(app, originalContainerLazy)
                app.container.settingsRepository.setAppLockEnabled(false)
                withTimeout(5_000) {
                    app.container.settingsRepository.settings
                        .first { !it.appLockEnabled }
                }
                shadowOf(keyguardManager).setIsDeviceSecure(false)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

    @Test
    fun lazyEngineInitializationSyncsForegroundStateAndTracksStopTransition() =
        runBlocking {
            val baseApp = RuntimeEnvironment.getApplication()
            // Headless AppContainer without started activity must keep engine in background (isForeground = false).
            val headlessContainer = AppContainer(baseApp)
            assertFalse(headlessContainer.engine.isForeground)
            headlessContainer.engine.shutdown()

            val freshApp = EasyTierApp()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val callbacks = activityLifecycleCallbacksOf(freshApp)
            val activity = Activity()

            callbacks.forEach { it.onActivityStarted(activity) }
            assertTrue(freshApp.isAppInForeground)
            assertFalse(freshApp.isContainerInitialized)

            // Accessing engine while startedActivityCount > 0 must initialize engine in foreground state.
            val engine = freshApp.container.engine
            assertTrue(freshApp.container.isEngineInitialized)
            assertTrue(engine.isForeground)

            // Subsequent onActivityStopped must transition engine back to background state.
            callbacks.forEach { it.onActivityStopped(activity) }
            assertFalse(freshApp.isAppInForeground)
            assertFalse(engine.isForeground)

            engine.shutdown()
            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            freshApp.onTerminate()
        }

    @Test
    fun concurrentActivityStopDuringLazyEngineConstructionDoesNotLeaveStaleForegroundState() =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val callbacks = activityLifecycleCallbacksOf(freshApp)
            val activity = Activity()

            // Start an activity so app is in foreground, then initialize container without engine.
            callbacks.forEach { it.onActivityStarted(activity) }
            val container = freshApp.container
            assertFalse(container.isEngineInitialized)

            // Pause inside engineLazy's dependency (diagnosticLogStoreLazy) so onActivityStopped races mid-construction.
            val enteredConstruction = CountDownLatch(1)
            val allowFinishConstruction = CountDownLatch(1)
            val logStoreLazyField = AppContainer::class.java.getDeclaredField("diagnosticLogStoreLazy")
            logStoreLazyField.isAccessible = true
            logStoreLazyField.set(
                container,
                lazy {
                    enteredConstruction.countDown()
                    assertTrue(allowFinishConstruction.await(5, TimeUnit.SECONDS))
                    DiagnosticLogStore()
                },
            )

            val engineRef = AtomicReference<EasyTierEngine>()
            val worker =
                Thread {
                    engineRef.set(container.engine)
                }
            worker.start()

            assertTrue(enteredConstruction.await(5, TimeUnit.SECONDS))
            // Transition app to background while engineLazy is still constructing EasyTierEngine.
            callbacks.forEach { it.onActivityStopped(activity) }
            assertFalse(freshApp.isAppInForeground)

            allowFinishConstruction.countDown()
            worker.join(5_000)
            assertFalse(worker.isAlive)

            val engine = requireNotNull(engineRef.get())
            assertFalse(
                "Engine must not remain stuck in foreground after concurrent onActivityStopped",
                engine.isForeground,
            )

            engine.shutdown()
            freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            freshApp.onTerminate()
        }

    @Test
    fun preInitializedEngineAndVpnControllerReceiveForegroundCallbacksOnZeroToOneTransition(): Unit =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "startup-foreground-cb-io")
                }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val multicastLock = FakeMulticastLockHandle()
            val testNetwork =
                SavedNetwork(
                    id = "preinit-fg-net",
                    enabled = true,
                    config = NetworkConfig(networkName = "preinit-fg-net"),
                )
            val testController =
                VpnController(
                    context = freshApp,
                    engine =
                        EasyTierEngine(
                            appContext = freshApp,
                            nativeBridge = FakeNativeEngineBridge(onCollectNetworkInfos = { "{}" }),
                            ioDispatcher = ioDispatcher,
                        ),
                    settingsFlow = MutableStateFlow(AppSettings(enableVpn = false)),
                    networksFlow = MutableStateFlow(listOf(testNetwork)),
                    setServiceDesiredRunning = {},
                    ioDispatcher = ioDispatcher,
                    connectivityBridge = FakeConnectivitySystemBridge(multicastLock = multicastLock),
                    sleepMonitorFactory = { _, _ -> FakeScreenSleepMonitor() },
                    serviceActions = FakeVpnServiceActions(),
                    startEngineInstance = { _, _ -> Result.success(Unit) },
                    stopEngineInstance = {},
                    stopAllEngineInstances = {},
                )

            try {
                // Pre-initialize both engine and vpnController while app is in background (0 started activities).
                val container = freshApp.container
                val engine = container.engine
                assertFalse(engine.isForeground)

                val vpnControllerLazyField = AppContainer::class.java.getDeclaredField("vpnControllerLazy")
                vpnControllerLazyField.isAccessible = true
                vpnControllerLazyField.set(container, lazyOf(testController))
                assertTrue(container.isVpnControllerInitialized)

                // Start VPN service with active Wi-Fi so VpnController.onAppForeground() triggers discovery burst.
                assertTrue(testController.startService(listOf(testNetwork)).isSuccess)
                withTimeout(5_000) {
                    while (!testController.serviceRunning.value || !testController.connectivityMonitor.isMonitoring) {
                        delay(10)
                    }
                }
                testController.connectivityMonitor.putActiveNetworkForTest("wifi-1", isWifi = true)
                assertFalse(multicastLock.isHeld)

                // 0 -> 1 activity transition must notify both pre-initialized engine and vpnController.
                val callbacks = activityLifecycleCallbacksOf(freshApp)
                val activity = Activity()
                callbacks.forEach { it.onActivityStarted(activity) }

                assertTrue(engine.isForeground)
                withTimeout(5_000) {
                    while (!multicastLock.isHeld) {
                        delay(10)
                    }
                }
                assertTrue(multicastLock.isHeld)

                callbacks.forEach { it.onActivityStopped(activity) }
                assertFalse(engine.isForeground)
            } finally {
                testController.shutdown()
                freshApp.container.engine.shutdown()
                ioExecutor.shutdownNow()
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
                freshApp.onTerminate()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

    @Suppress("UNCHECKED_CAST")
    private fun activityLifecycleCallbacksOf(app: Application): List<Application.ActivityLifecycleCallbacks> {
        val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
        callbacksField.isAccessible = true
        return callbacksField.get(app) as List<Application.ActivityLifecycleCallbacks>
    }

    private class TrackingSharedPrefsContext(
        base: Context,
        private val mainThreadPrefsReads: AtomicInteger,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(
            name: String?,
            mode: Int,
        ): SharedPreferences {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadPrefsReads.incrementAndGet()
            }
            return super.getSharedPreferences(name, mode)
        }
    }
}
