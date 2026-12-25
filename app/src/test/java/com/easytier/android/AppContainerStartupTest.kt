package com.easytier.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import android.os.StrictMode
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.vpn.ControllableShadowTileService
import com.easytier.android.core.vpn.QuickSettingsTileService
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.SettingsRepository
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger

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
    fun quickSettingsTileColdStartDoesNotAccessContainerSynchronouslyOnMainThread() {
        val freshApp = EasyTierApp()
        val baseApp = RuntimeEnvironment.getApplication()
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

        assertEquals(0, mainThreadContainerAccesses.get())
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
