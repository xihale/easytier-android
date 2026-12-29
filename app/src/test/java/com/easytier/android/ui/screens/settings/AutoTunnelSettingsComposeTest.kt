package com.easytier.android.ui.screens.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.vpn.AutoTunnelNetworkState
import com.easytier.android.core.vpn.NetworkTransport
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.data.update.UpdateCheckResult
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class AutoTunnelSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class TestLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.CREATED,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    private fun createTestViewModel(
        repo: SettingsRepository,
        ioDispatcher: CoroutineDispatcher,
    ): SettingsViewModel =
        SettingsViewModel(
            repoProvider = { repo },
            apkUpdaterProvider = { error("apkUpdaterProvider not used in test") },
            checkUpdateAction = { UpdateCheckResult.UpToDate },
            recordUpdateCheckAction = { _, _, _ -> },
            ioDispatcher = ioDispatcher,
            serviceRunningProvider = { MutableStateFlow(false) },
        )

    @Test
    fun `denied location permission shows warning banner and supports manual ssid add and remove`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = false,
                trustedWifiSsids = setOf("Home_Fiber_5G"),
                autoTunnelWifiStopDelaySec = 5,
            ),
        )
        var permissionRequested = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.DENIED,
                    currentWifiSsid = null,
                    onToggleEnabled = { settings = settings.copy(autoTunnelEnabled = it) },
                    onRequestLocationPermission = { permissionRequested++ },
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = { ssid ->
                        settings = settings.copy(trustedWifiSsids = settings.trustedWifiSsids + ssid)
                    },
                    onRemoveSsid = { ssid ->
                        settings = settings.copy(trustedWifiSsids = settings.trustedWifiSsids - ssid)
                    },
                    onToggleUntrustedWifi = { settings = settings.copy(autoTunnelOnUntrustedWifi = it) },
                    onToggleMobileData = { settings = settings.copy(autoTunnelOnMobileData = it) },
                    onToggleEthernet = { settings = settings.copy(autoTunnelOnEthernet = it) },
                    onSelectWifiStopDelay = { settings = settings.copy(autoTunnelWifiStopDelaySec = it) },
                    onToggleStopOnNoInternet = { settings = settings.copy(autoTunnelStopOnNoInternet = it) },
                    onTogglePauseOnCaptivePortal = { settings = settings.copy(autoTunnelPauseOnCaptivePortal = it) },
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Denied permission banner is displayed and triggers permission request when tapped.
        composeRule.onNodeWithText("Transport-only mode", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Grant location access").performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequested)

        // Master toggle updates enabled state.
        composeRule.onNodeWithText("Enable auto-tunneling").performClick()
        composeRule.waitForIdle()
        assertTrue(settings.autoTunnelEnabled)

        // Trusted SSID is rendered and can be removed.
        composeRule.onNodeWithText("Home_Fiber_5G").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Remove Home_Fiber_5G").performClick()
        composeRule.waitForIdle()
        assertFalse("Home_Fiber_5G" in settings.trustedWifiSsids)

        // Manual SSID dialog adds a new trusted SSID.
        composeRule.onNodeWithText("Add manually").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Studio_WiFi")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertTrue("Studio_WiFi" in settings.trustedWifiSsids)
    }

    @Test
    fun `granted location permission shows green privacy card and stop delay dialog updates value`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = true,
                trustedWifiSsids = setOf("Home_Fiber_5G"),
                autoTunnelWifiStopDelaySec = 5,
            ),
        )
        var addCurrentCalls = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = "Home_Fiber_5G",
                    onToggleEnabled = { settings = settings.copy(autoTunnelEnabled = it) },
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = { addCurrentCalls++ },
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = { settings = settings.copy(autoTunnelOnUntrustedWifi = it) },
                    onToggleMobileData = { settings = settings.copy(autoTunnelOnMobileData = it) },
                    onToggleEthernet = { settings = settings.copy(autoTunnelOnEthernet = it) },
                    onSelectWifiStopDelay = { settings = settings.copy(autoTunnelWifiStopDelaySec = it) },
                    onToggleStopOnNoInternet = { settings = settings.copy(autoTunnelStopOnNoInternet = it) },
                    onTogglePauseOnCaptivePortal = { settings = settings.copy(autoTunnelPauseOnCaptivePortal = it) },
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Background location granted for SSID matching").assertIsDisplayed()
        composeRule.onNodeWithText("Connected now · VPN stays off").assertIsDisplayed()

        composeRule.onNodeWithText("+ Add current Wi-Fi").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, addCurrentCalls)

        composeRule.onNodeWithText("Wi-Fi stop delay").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("10 sec").performClick()
        composeRule.waitForIdle()
        assertEquals(10, settings.autoTunnelWifiStopDelaySec)
    }

    @Test
    fun `initial composition and ON_RESUME never read wifi ssid on main thread`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val mainThread = Looper.getMainLooper().thread
        val mainThreadCalls = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            runBlocking {
                repo.addTrustedWifiSsid("Home_Fiber_5G")
                withTimeout(5_000L) {
                    repo.settings.first { "Home_Fiber_5G" in it.trustedWifiSsids }
                }
            }
            val vm = createTestViewModel(repo, bgDispatcher)

            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { WifiLocationPermissionState.GRANTED },
                            readCurrentWifiSsid = {
                                if (Thread.currentThread() === mainThread) {
                                    mainThreadCalls.incrementAndGet()
                                }
                                totalCalls.incrementAndGet()
                                "Home_Fiber_5G"
                            },
                        )
                    }
                }
            }

            // Initial composition must not call readCurrentWifiSsid synchronously.
            composeRule.waitForIdle()
            assertEquals(0, mainThreadCalls.get())
            assertEquals(0, totalCalls.get())

            // ON_RESUME triggers a single asynchronous lookup off the main thread.
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_START)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Connected now · VPN stays off").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Connected now · VPN stays off").assertIsDisplayed()
            assertEquals(0, mainThreadCalls.get())
            assertEquals(1, totalCalls.get())
        } finally {
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `stale in-flight refresh is cancelled by newer ON_RESUME and cleared when permission is denied`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val mainThread = Looper.getMainLooper().thread
        val mainThreadCalls = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val permissionRef = AtomicReference(WifiLocationPermissionState.GRANTED)
        val firstLookupStarted = CountDownLatch(1)
        val releaseFirstLookup = CountDownLatch(1)
        val bgExecutor = Executors.newFixedThreadPool(2)
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            runBlocking {
                repo.addTrustedWifiSsid("Fresh_WiFi")
                withTimeout(5_000L) {
                    repo.settings.first { "Fresh_WiFi" in it.trustedWifiSsids }
                }
            }
            val vm = createTestViewModel(repo, bgDispatcher)

            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { permissionRef.get() },
                            readCurrentWifiSsid = {
                                if (Thread.currentThread() === mainThread) {
                                    mainThreadCalls.incrementAndGet()
                                }
                                val callIndex = totalCalls.incrementAndGet()
                                if (callIndex == 1) {
                                    firstLookupStarted.countDown()
                                    releaseFirstLookup.await(5, TimeUnit.SECONDS)
                                    "Stale_WiFi"
                                } else {
                                    "Fresh_WiFi"
                                }
                            },
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_START)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            assertTrue(firstLookupStarted.await(5, TimeUnit.SECONDS))

            // Second ON_RESUME cancels the first refresh and resolves to Fresh_WiFi.
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Connected now · VPN stays off").fetchSemanticsNodes().isNotEmpty()
            }

            // Releasing the stale first lookup must not overwrite Fresh_WiFi.
            releaseFirstLookup.countDown()
            composeRule.waitForIdle()
            assertEquals(0, mainThreadCalls.get())
            assertEquals(2, totalCalls.get())
            composeRule.onNodeWithText("Connected now · VPN stays off").assertIsDisplayed()

            // When permission becomes DENIED, ON_RESUME clears currentWifiSsid without calling readCurrentWifiSsid.
            permissionRef.set(WifiLocationPermissionState.DENIED)
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Connected now · VPN stays off").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(0, mainThreadCalls.get())
            assertEquals(2, totalCalls.get())
        } finally {
            releaseFirstLookup.countDown()
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `add current wifi runs once off main thread, guards rapid taps, and preserves snackbar outcomes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val mainThread = Looper.getMainLooper().thread
        val mainThreadCalls = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val permissionRef = AtomicReference(WifiLocationPermissionState.GRANTED)
        val nextSsidRef = AtomicReference<String?>("New_Office_WiFi")
        val blockLookupStarted = AtomicReference<CountDownLatch?>(null)
        val blockLookupRelease = AtomicReference<CountDownLatch?>(null)
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            runBlocking {
                repo.addTrustedWifiSsid("Existing_WiFi")
                withTimeout(5_000L) {
                    repo.settings.first { "Existing_WiFi" in it.trustedWifiSsids }
                }
            }
            val vm = createTestViewModel(repo, bgDispatcher)

            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { permissionRef.get() },
                            readCurrentWifiSsid = {
                                if (Thread.currentThread() === mainThread) {
                                    mainThreadCalls.incrementAndGet()
                                }
                                totalCalls.incrementAndGet()
                                blockLookupStarted.get()?.countDown()
                                blockLookupRelease.get()?.await(5, TimeUnit.SECONDS)
                                nextSsidRef.get()
                            },
                        )
                    }
                }
            }

            // 1. Rapid double-tap on "+ Add current Wi-Fi" invokes reader only once off main thread.
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            blockLookupStarted.set(started)
            blockLookupRelease.set(release)

            val addButton = composeRule.onNodeWithText("+ Add current Wi-Fi").performScrollTo()
            addButton.performClick()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // Second rapid tap while first lookup is still in flight must be ignored.
            addButton.performClick()
            composeRule.waitForIdle()
            assertEquals(1, totalCalls.get())
            assertEquals(0, mainThreadCalls.get())

            blockLookupStarted.set(null)
            blockLookupRelease.set(null)
            release.countDown()

            val addedMessage = context.getString(R.string.auto_tunnel_snackbar_added, "New_Office_WiFi")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(addedMessage).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(addedMessage).assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("New_Office_WiFi").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, totalCalls.get())
            assertEquals(0, mainThreadCalls.get())

            // 2. Already-trusted SSID branch.
            nextSsidRef.set("Existing_WiFi")
            addButton.performClick()
            val alreadyTrustedMessage = context.getString(R.string.auto_tunnel_snackbar_already_trusted, "Existing_WiFi")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(alreadyTrustedMessage).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(alreadyTrustedMessage).assertIsDisplayed()
            assertEquals(2, totalCalls.get())
            assertEquals(0, mainThreadCalls.get())

            // 3. Null SSID branch.
            nextSsidRef.set(null)
            addButton.performClick()
            val noWifiMessage = context.getString(R.string.auto_tunnel_snackbar_no_wifi)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(noWifiMessage).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(noWifiMessage).assertIsDisplayed()
            assertEquals(3, totalCalls.get())
            assertEquals(0, mainThreadCalls.get())

            // 4. Denied permission branch shows location-required snackbar without calling readCurrentWifiSsid.
            permissionRef.set(WifiLocationPermissionState.DENIED)
            addButton.performClick()
            val needLocationMessage = context.getString(R.string.auto_tunnel_snackbar_need_location)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(needLocationMessage).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(needLocationMessage).assertIsDisplayed()
            assertEquals(3, totalCalls.get())
            assertEquals(0, mainThreadCalls.get())
        } finally {
            blockLookupRelease.get()?.countDown()
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `foreground-only and location-off states show consistent non-watching subtitles and location action`() {
        var permissionState by mutableStateOf(WifiLocationPermissionState.FOREGROUND_ONLY)
        var locationSettingsClicks = 0
        var permissionRequestClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = AppSettings(autoTunnelEnabled = true),
                    permissionState = permissionState,
                    currentWifiSsid = null,
                    onToggleEnabled = {},
                    onRequestLocationPermission = { permissionRequestClicks++ },
                    onOpenAppSettings = {},
                    onOpenLocationSettings = { locationSettingsClicks++ },
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // FOREGROUND_ONLY must not show "Watching Wi-Fi SSIDs".
        composeRule
            .onNodeWithText("Background location needed · Mobile data & Ethernet only")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Foreground only").assertIsDisplayed()
        composeRule.onNodeWithText("Allow all the time").performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequestClicks)

        // LOCATION_SERVICES_OFF shows location-off copy and direct Location settings action.
        composeRule.runOnIdle {
            permissionState = WifiLocationPermissionState.LOCATION_SERVICES_OFF
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("System Location is off · Mobile data & Ethernet only")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Location off").assertIsDisplayed()
        composeRule.onNodeWithText("Open Location settings").performClick()
        composeRule.waitForIdle()
        assertEquals(1, locationSettingsClicks)
    }

    @Test
    fun `empty enabled networks and empty triggers show non-watching subtitles instead of Watching`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = true,
                autoTunnelOnMobileData = true,
                autoTunnelOnEthernet = false,
            ),
        )
        var enabledNetworkCount by mutableStateOf(0)

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = null,
                    enabledNetworkCount = enabledNetworkCount,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // 0 enabled networks -> no-network subtitle, never Watching.
        composeRule
            .onNodeWithText("No network selected · Auto-tunnel cannot connect")
            .assertIsDisplayed()

        // >=1 enabled network but all triggers disabled -> no-triggers subtitle, never Watching.
        composeRule.runOnIdle {
            enabledNetworkCount = 1
            settings =
                settings.copy(
                    autoTunnelOnUntrustedWifi = false,
                    autoTunnelOnMobileData = false,
                    autoTunnelOnEthernet = false,
                )
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("No network triggers enabled · Auto-tunnel is idle")
            .assertIsDisplayed()
    }

    @Test
    fun `add current wifi when location services are off shows location-off snackbar with direct settings action`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val ssidReads = AtomicInteger(0)
        val locationSettingsOpened = AtomicInteger(0)
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            val vm = createTestViewModel(repo, bgDispatcher)
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { WifiLocationPermissionState.LOCATION_SERVICES_OFF },
                            readCurrentWifiSsid = {
                                ssidReads.incrementAndGet()
                                "Home_WiFi"
                            },
                            openLocationSettings = { locationSettingsOpened.incrementAndGet() },
                        )
                    }
                }
            }

            composeRule.onNodeWithText("+ Add current Wi-Fi").performScrollTo().performClick()
            val locationOffMsg = context.getString(R.string.auto_tunnel_snackbar_location_off)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(locationOffMsg).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(locationOffMsg).assertIsDisplayed()
            assertEquals(0, ssidReads.get())

            // Snackbar action opens Android Location settings directly.
            val actionNodes =
                composeRule.onAllNodesWithText(context.getString(R.string.auto_tunnel_perm_action_location_settings))
            actionNodes[actionNodes.fetchSemanticsNodes().lastIndex].performClick()
            composeRule.waitForIdle()
            assertEquals(1, locationSettingsOpened.get())
        } finally {
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `permanent denial on foreground and background permission requests shows actionable app settings fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val permissionRef = AtomicReference(WifiLocationPermissionState.DENIED)
        val appSettingsOpened = AtomicInteger(0)
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        val deniedRegistryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            @Suppress("UNCHECKED_CAST")
                            val result: O =
                                when (input) {
                                    is Array<*> -> {
                                        mapOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION to false,
                                            Manifest.permission.ACCESS_COARSE_LOCATION to false,
                                        ) as O
                                    }

                                    else -> {
                                        false as O
                                    }
                                }
                            dispatchResult(requestCode, result)
                        }
                    }
            }

        try {
            val vm = createTestViewModel(repo, bgDispatcher)
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides lifecycleOwner,
                        LocalActivityResultRegistryOwner provides deniedRegistryOwner,
                    ) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { permissionRef.get() },
                            readCurrentWifiSsid = { null },
                            openAppSettings = {
                                appSettingsOpened.incrementAndGet()
                                true
                            },
                            shouldShowPermissionRationale = { _, _ -> false },
                        )
                    }
                }
            }

            // 1. Foreground permanent denial shows actionable snackbar and opens app settings on action click.
            composeRule.onNodeWithText("Grant location access").performClick()
            val blockedMsg = context.getString(R.string.auto_tunnel_snackbar_permission_permanently_denied)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(blockedMsg).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(blockedMsg).assertIsDisplayed()
            val settingsActionNodes =
                composeRule.onAllNodesWithText(context.getString(R.string.auto_tunnel_perm_action_settings))
            settingsActionNodes[settingsActionNodes.fetchSemanticsNodes().lastIndex].performClick()
            composeRule.waitForIdle()
            assertEquals(1, appSettingsOpened.get())

            // 2. Background permanent denial also shows actionable snackbar and opens app settings.
            permissionRef.set(WifiLocationPermissionState.FOREGROUND_ONLY)
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Allow all the time").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Allow all the time").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(blockedMsg).fetchSemanticsNodes().isNotEmpty()
            }
            val bgSettingsActionNodes =
                composeRule.onAllNodesWithText(context.getString(R.string.auto_tunnel_perm_action_settings))
            bgSettingsActionNodes[bgSettingsActionNodes.fetchSemanticsNodes().lastIndex].performClick()
            composeRule.waitForIdle()
            assertEquals(2, appSettingsOpened.get())
        } finally {
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `open app settings shows failure snackbar when startActivity throws ActivityNotFoundException`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            val vm = createTestViewModel(repo, bgDispatcher)
            val openSettingsLabel = context.getString(R.string.auto_tunnel_perm_action_settings)
            val expectedError = context.getString(R.string.auto_tunnel_snackbar_open_settings_failed)

            composeRule.setContent {
                EasyTierTheme {
                    val hostContext = LocalContext.current
                    val failingContext =
                        remember(hostContext) {
                            object : ContextWrapper(hostContext) {
                                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No settings activity")
                            }
                        }
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides lifecycleOwner,
                        LocalContext provides failingContext,
                    ) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            readPermissionState = { WifiLocationPermissionState.DENIED },
                            readCurrentWifiSsid = { null },
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(openSettingsLabel).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(openSettingsLabel).performClick()
            composeRule.waitForIdle()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        } finally {
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }

    @Test
    fun `status card renders trusted wifi, untrusted wifi actions, and captive portal warning`() {
        var settings by mutableStateOf(
            AppSettings(
                autoTunnelEnabled = true,
                trustedWifiSsids = setOf("Home_Fiber_5G"),
            ),
        )
        var networkState by mutableStateOf(
            AutoTunnelNetworkState(
                transport = NetworkTransport.WIFI,
                wifiSsid = "Cafe_Guest_5G",
                hasInternet = true,
                hasValidatedInternet = true,
                locationPermissionGranted = true,
            ),
        )
        val copiedSsids = mutableListOf<String>()

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = settings,
                    permissionState = WifiLocationPermissionState.GRANTED,
                    currentWifiSsid = networkState.normalizedSsid,
                    networkState = networkState,
                    onToggleEnabled = {},
                    onRequestLocationPermission = {},
                    onOpenAppSettings = {},
                    onCopySsid = { copiedSsids.add(it) },
                    onTrustSsid = { ssid ->
                        settings = settings.copy(trustedWifiSsids = settings.trustedWifiSsids + ssid)
                    },
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Untrusted Wi-Fi shows SSID, Untrusted badge, Copy SSID, and Add to trusted.
        composeRule.onNodeWithTag("auto_tunnel_network_status_card").assertIsDisplayed()
        composeRule.onNodeWithText("Cafe_Guest_5G").assertIsDisplayed()
        composeRule.onNodeWithText("Untrusted").assertIsDisplayed()
        composeRule.onNodeWithText("Copy SSID").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Cafe_Guest_5G"), copiedSsids)

        // One-tap Add to trusted promotes Cafe_Guest_5G to Trusted and hides Add to trusted.
        composeRule.onNodeWithText("Add to trusted").performClick()
        composeRule.waitForIdle()
        assertTrue("Cafe_Guest_5G" in settings.trustedWifiSsids)
        composeRule.onNodeWithText("Trusted").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Add to trusted").fetchSemanticsNodes().isEmpty())

        // Captive portal shows concise warning subtitle while keeping transport label visible.
        composeRule.runOnIdle {
            networkState = networkState.copy(isCaptivePortal = true, hasValidatedInternet = false)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Wi-Fi").assertIsDisplayed()
        composeRule.onNodeWithText("Captive portal sign-in required").assertIsDisplayed()
    }

    @Test
    fun `status card renders permission setup prompts and non-wifi transports`() {
        var permissionState by mutableStateOf(WifiLocationPermissionState.DENIED)
        var networkState by mutableStateOf(
            AutoTunnelNetworkState(
                transport = NetworkTransport.WIFI,
                wifiSsid = null,
                hasInternet = true,
                hasValidatedInternet = true,
                locationPermissionGranted = false,
            ),
        )
        var permissionRequests = 0
        var locationSettingsClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                AutoTunnelSettingsContent(
                    settings = AppSettings(autoTunnelEnabled = true),
                    permissionState = permissionState,
                    currentWifiSsid = networkState.normalizedSsid,
                    networkState = networkState,
                    onToggleEnabled = {},
                    onRequestLocationPermission = { permissionRequests++ },
                    onOpenAppSettings = {},
                    onOpenLocationSettings = { locationSettingsClicks++ },
                    onAddCurrentWifi = {},
                    onAddManualSsid = {},
                    onRemoveSsid = {},
                    onToggleUntrustedWifi = {},
                    onToggleMobileData = {},
                    onToggleEthernet = {},
                    onSelectWifiStopDelay = {},
                    onToggleStopOnNoInternet = {},
                    onTogglePauseOnCaptivePortal = {},
                    onAddQuickSettingsTile = {},
                    onBack = {},
                )
            }
        }

        // Denied permission on Wi-Fi shows unavailable notice and inline Set up action.
        composeRule.onNodeWithText("Wi-Fi name unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequests)

        // Location services off wires Set up to location settings.
        composeRule.runOnIdle {
            permissionState = WifiLocationPermissionState.LOCATION_SERVICES_OFF
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Set up").performClick()
        composeRule.waitForIdle()
        assertEquals(1, locationSettingsClicks)

        // Mobile data state
        composeRule.runOnIdle {
            permissionState = WifiLocationPermissionState.GRANTED
            networkState =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.CELLULAR,
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                )
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText("Mobile data") and hasAnyAncestor(hasTestTag("auto_tunnel_network_status_card")))
            .assertIsDisplayed()

        // Ethernet state
        composeRule.runOnIdle {
            networkState =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.ETHERNET,
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                )
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText("Ethernet") and hasAnyAncestor(hasTestTag("auto_tunnel_network_status_card")))
            .assertIsDisplayed()

        // Offline state
        composeRule.runOnIdle {
            networkState =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.NONE,
                    hasInternet = false,
                    hasValidatedInternet = false,
                    locationPermissionGranted = true,
                )
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText("Offline") and hasAnyAncestor(hasTestTag("auto_tunnel_network_status_card")))
            .assertIsDisplayed()
    }

    @Test
    fun `screen merges foreground SSID when FOREGROUND_ONLY, supports copy snackbar, and falls back when live flow is null`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val liveFlow =
            MutableStateFlow<AutoTunnelNetworkState?>(
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = null,
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = false,
                ),
            )
        val bgExecutor = Executors.newSingleThreadExecutor()
        val bgDispatcher = bgExecutor.asCoroutineDispatcher()
        val repoScope = CoroutineScope(SupervisorJob() + bgDispatcher)
        val repo = SettingsRepository(context, scope = repoScope, ioDispatcher = bgDispatcher)

        try {
            val vm = createTestViewModel(repo, bgDispatcher)
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        AutoTunnelSettingsScreen(
                            vm = vm,
                            onBack = {},
                            ioDispatcher = bgDispatcher,
                            liveNetworkStateFlow = liveFlow,
                            readPermissionState = { WifiLocationPermissionState.FOREGROUND_ONLY },
                            readCurrentWifiSsid = { "Lobby_Guest_WiFi" },
                            readCurrentNetworkState = {
                                AutoTunnelNetworkState(
                                    transport = NetworkTransport.ETHERNET,
                                    hasInternet = true,
                                    hasValidatedInternet = true,
                                    locationPermissionGranted = false,
                                )
                            },
                        )
                    }
                }
            }

            // ON_RESUME reads foreground SSID and merges it into the live FOREGROUND_ONLY Wi-Fi snapshot.
            composeRule.runOnIdle {
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_START)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Lobby_Guest_WiFi").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Lobby_Guest_WiFi").assertIsDisplayed()
            composeRule.onNodeWithText("Untrusted").assertIsDisplayed()
            composeRule.onNodeWithText("Set up").assertIsDisplayed()

            // Copy SSID writes clipboard and displays short confirmation snackbar.
            composeRule.onNodeWithText("Copy SSID").performClick()
            val copiedMsg = context.getString(R.string.auto_tunnel_snackbar_ssid_copied)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText(copiedMsg).fetchSemanticsNodes().isNotEmpty()
            }
            val clipboardManager = context.getSystemService(ClipboardManager::class.java)
            assertEquals(
                "Lobby_Guest_WiFi",
                clipboardManager.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString(),
            )

            // When Auto-Tunnel stops (liveFlow becomes null), UI falls back to readCurrentNetworkState.
            composeRule.runOnIdle {
                liveFlow.value = null
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule
                    .onAllNodesWithText("Ethernet")
                    .fetchSemanticsNodes()
                    .size >= 2
            }
            composeRule
                .onNode(hasText("Ethernet") and hasAnyAncestor(hasTestTag("auto_tunnel_network_status_card")))
                .assertIsDisplayed()
        } finally {
            repoScope.cancel()
            bgDispatcher.close()
            bgExecutor.shutdownNow()
        }
    }
}
