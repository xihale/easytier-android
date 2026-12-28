package com.easytier.android.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.core.vpn.VpnGrantTrampolineActivity
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.screens.editor.NetworkEditorScreen
import com.easytier.android.ui.screens.networks.NetworksScreen
import com.easytier.android.ui.screens.status.StatusScreen
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowVpnService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class VpnPermissionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeActivityResultRegistry(
        private val onLaunch: (contract: ActivityResultContract<*, *>, input: Any?) -> Any?,
    ) : ActivityResultRegistry() {
        val launchedInputs = mutableListOf<Any?>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launchedInputs += input
            val rawResult = onLaunch.invoke(contract, input)

            @Suppress("UNCHECKED_CAST")
            val result =
                if (contract is ActivityResultContracts.RequestPermission && rawResult !is Boolean) {
                    false as O
                } else {
                    rawResult as O
                }
            dispatchResult(requestCode, result)
        }
    }

    private fun registryOwner(registry: ActivityResultRegistry) =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }

    private fun setActiveVpnTransport(
        app: EasyTierApp,
        active: Boolean,
    ) {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = ShadowNetworkCapabilities.newInstance()
        val shadowCaps = Shadows.shadowOf(caps)
        if (active) {
            shadowCaps.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        } else {
            shadowCaps.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        }
        Shadows.shadowOf(cm).setNetworkCapabilities(network, caps)
        app.container.vpnController.connectivityMonitor
            .start()
        app.container.vpnController.connectivityMonitor
            .stop()
    }

    private object FakeNativeEngineBridge : NativeEngineBridge {
        override fun runNetworkInstance(config: String): Int = 0

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

        override fun collectNetworkInfos(maxLength: Int): String = "{}"

        override fun getLastError(): String? = null
    }

    @Before
    fun resetState() {
        EasyTierEngine.nativeBridgeForTest = FakeNativeEngineBridge
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        app.container.vpnController.stopService()
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(null)
        ShadowToast.reset()
        runBlocking {
            app.container.engine.stopAll()
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.settingsRepository.setVpnEnabled(true)
            app.container.settingsRepository.setSocks5(false, 1080)
            app.container.settingsRepository.setNotificationPermissionPrompted(false)
        }
    }

    @After
    fun tearDown() {
        EasyTierEngine.nativeBridgeForTest = null
    }

    private fun waitForContentDescription(description: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntilMainIdle(
        timeoutMillis: Long = 3_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    @Test
    fun `cold launch of MainActivity on Android 13+ does not request POST_NOTIFICATIONS`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val shadowActivity = Shadows.shadowOf(activity)

        assertNull(
            "MainActivity should not request POST_NOTIFICATIONS on cold launch",
            shadowActivity.lastRequestedPermission,
        )
        assertNull(
            "MainActivity should not start any permission activity on cold launch",
            shadowActivity.nextStartedActivityForResult,
        )

        controller.pause().stop().destroy()
    }

    @Test
    fun `shouldPromptNotificationPermission gates on Android 13+, grant status, and prompted flag`() {
        assertFalse(shouldPromptNotificationPermission(sdkInt = 32, alreadyGranted = false, alreadyPrompted = false))
        assertFalse(shouldPromptNotificationPermission(sdkInt = 33, alreadyGranted = true, alreadyPrompted = false))
        assertFalse(shouldPromptNotificationPermission(sdkInt = 33, alreadyGranted = false, alreadyPrompted = true))
        assertTrue(shouldPromptNotificationPermission(sdkInt = 33, alreadyGranted = false, alreadyPrompted = false))
        assertTrue(shouldPromptNotificationPermission(sdkInt = 34, alreadyGranted = false, alreadyPrompted = false))
    }

    @Test
    fun `rememberWithVpnPermission bypasses VpnService prepare when enabled is false`() {
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        var blockCount = 0
        var deniedCount = 0
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        lateinit var trigger: () -> Unit

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                trigger =
                    rememberWithVpnPermission(
                        enabled = false,
                        onDenied = { deniedCount++ },
                    ) {
                        blockCount++
                    }
            }
        }

        composeRule.runOnIdle { trigger() }

        assertEquals(0, registry.launchedInputs.size)
        assertEquals(1, blockCount)
        assertEquals(0, deniedCount)
    }

    @Test
    fun `rememberWithVpnPermission resets pending and invokes onDenied on cancel then succeeds on retry`() {
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        var nextResultCode = Activity.RESULT_CANCELED
        var blockCount = 0
        var deniedCount = 0
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(nextResultCode, null)
            }
        lateinit var trigger: () -> Unit

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                trigger =
                    rememberWithVpnPermission(
                        enabled = true,
                        onDenied = { deniedCount++ },
                    ) {
                        blockCount++
                    }
            }
        }

        // First attempt: user cancels VPN consent dialog
        composeRule.runOnIdle { trigger() }
        assertEquals(1, registry.launchedInputs.size)
        assertEquals(0, blockCount)
        assertEquals(1, deniedCount)

        // Second attempt: user retries and approves
        nextResultCode = Activity.RESULT_OK
        composeRule.runOnIdle { trigger() }
        assertEquals(2, registry.launchedInputs.size)
        assertEquals(1, blockCount)
        assertEquals(1, deniedCount)
    }

    @Test
    fun `rememberFirstStartNotificationRequester prompts once and persists prompted flag after denial`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val repo = app.container.settingsRepository
        runBlocking { repo.setNotificationPermissionPrompted(false) }

        val registry = FakeActivityResultRegistry { _, _ -> false }
        var showFirstHost by mutableStateOf(true)
        lateinit var trigger: () -> Unit

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                if (showFirstHost) {
                    trigger = rememberFirstStartNotificationRequester(repo)
                } else {
                    trigger = rememberFirstStartNotificationRequester(repo)
                }
            }
        }

        // First service start: prompts POST_NOTIFICATIONS once and persists flag
        composeRule.runOnIdle { trigger() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            registry.launchedInputs.size == 1
        }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), registry.launchedInputs)
        assertTrue(runBlocking { repo.settings.first().notificationPermissionPrompted })

        // Subsequent start in same session does not re-prompt
        composeRule.runOnIdle { trigger() }
        composeRule.waitForIdle()
        assertEquals(1, registry.launchedInputs.size)

        // Simulated relaunch / fresh composable host still respects persisted flag
        showFirstHost = false
        composeRule.waitForIdle()
        composeRule.runOnIdle { trigger() }
        composeRule.waitForIdle()
        assertEquals(1, registry.launchedInputs.size)
    }

    @Test
    fun `NetworksScreen shows no-enabled-networks snackbar without launching VpnService prepare`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val disabled =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "disabled-net",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                ).copy(enabled = false)
        runBlocking { app.container.networksRepository.save(disabled) }
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_OK, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworksScreen(
                        container = app.container,
                        onCreateNetwork = {},
                        onEditNetwork = {},
                        onOpenStatus = {},
                    )
                }
            }
        }

        val toggleCd = app.getString(R.string.hero_service_cd)
        waitForContentDescription(toggleCd)
        composeRule.onNodeWithContentDescription(toggleCd).performClick()
        composeRule.waitForIdle()

        assertEquals(
            "VpnService.prepare must not be launched when zero networks are enabled",
            0,
            registry.launchedInputs.size,
        )
        composeRule
            .onNodeWithText(app.getString(R.string.error_no_enabled_networks))
            .assertIsDisplayed()
    }

    @Test
    fun `isAnotherVpnActive detects TRANSPORT_VPN on active network`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = false)
        assertFalse(isAnotherVpnActive(app))

        setActiveVpnTransport(app, active = true)
        assertTrue(isAnotherVpnActive(app))
    }

    @Test
    fun `openVpnSettings falls back with toast when no activity handles VPN settings intent`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val failingContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No VPN settings activity")
            }

        assertFalse(openVpnSettings(failingContext))
        assertEquals(
            app.getString(R.string.vpn_recovery_open_settings_failed),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun `rememberWithVpnPermission shows conflict dialog when TRANSPORT_VPN is active and supports settings, proxy, and retry`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        var nextResultCode = Activity.RESULT_CANCELED
        var blockCount = 0
        var deniedCount = 0
        var proxyCount = 0
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(nextResultCode, null)
            }

        @Composable
        fun VpnPermissionTestHost() {
            val trigger =
                rememberWithVpnPermission(
                    enabled = true,
                    onDenied = { deniedCount++ },
                    onUseProxyMode = { proxyCount++ },
                ) {
                    blockCount++
                }
            Button(onClick = trigger) {
                Text("Start VPN")
            }
        }

        val owner = registryOwner(registry)
        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    VpnPermissionTestHost()
                }
            }
        }

        // Denied while another VPN is active -> opens conflict dialog
        composeRule.onNodeWithText("Start VPN").performClick()
        composeRule.waitForIdle()
        assertEquals(1, deniedCount)
        assertEquals(0, blockCount)
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_body)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_try_again)).assertIsDisplayed()

        // Clicking Open VPN settings launches ACTION_VPN_SETTINGS
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()
        val launchedSettings = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(launchedSettings)
        assertEquals(Settings.ACTION_VPN_SETTINGS, launchedSettings.action)

        // Clicking Use Proxy / Clash mode dismisses dialog and triggers callback
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, proxyCount)
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.vpn_recovery_conflict_title))
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Trigger again, deny, then tap Try again after approval -> succeeds
        composeRule.onNodeWithText("Start VPN").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()
        nextResultCode = Activity.RESULT_OK
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_try_again)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, blockCount)
    }

    @Test
    fun `rememberWithVpnPermission shows retry dialog when no other VPN is active and retries inline`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        var nextResultCode = Activity.RESULT_CANCELED
        var blockCount = 0
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(nextResultCode, null)
            }
        lateinit var trigger: () -> Unit

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    trigger =
                        rememberWithVpnPermission(
                            enabled = true,
                            onUseProxyMode = {},
                        ) {
                            blockCount++
                        }
                }
            }
        }

        composeRule.runOnIdle { trigger() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_retry_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_retry_body)).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.vpn_recovery_open_settings))
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Tap Try again -> re-launches prepare and runs block when granted
        nextResultCode = Activity.RESULT_OK
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_try_again)).performClick()
        composeRule.waitForIdle()
        assertEquals(2, registry.launchedInputs.size)
        assertEquals(1, blockCount)
    }

    @Test
    fun `NetworksScreen opens recovery dialog in retry and conflict modes when VPN permission is canceled`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val standaloneEnabled =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "solo-net",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                ).copy(enabled = true)
        runBlocking { app.container.networksRepository.save(standaloneEnabled) }

        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworksScreen(
                        container = app.container,
                        onCreateNetwork = {},
                        onEditNetwork = {},
                        onOpenStatus = {},
                        onOpenClashHelp = { openedClashHelp++ },
                    )
                }
            }
        }

        val toggleCd = app.getString(R.string.hero_service_cd)
        waitForContentDescription(toggleCd)

        // Non-conflict denial shows retry dialog
        composeRule.onNodeWithContentDescription(toggleCd).performClick()
        composeRule.waitForIdle()
        assertEquals(1, registry.launchedInputs.size)
        composeRule
            .onNodeWithText(app.getString(R.string.vpn_recovery_retry_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.common_cancel)).performClick()
        composeRule.waitForIdle()

        // Conflict denial shows conflict dialog and Use Proxy / Clash mode switches settings + navigates
        setActiveVpnTransport(app, active = true)
        composeRule.onNodeWithContentDescription(toggleCd).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title))
            .performClick()
        waitUntilMainIdle { openedClashHelp == 1 }
        val updatedSettings =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        assertFalse(updatedSettings.enableVpn)
        assertTrue(updatedSettings.enableSocks5)
        assertTrue(
            "NetworksScreen proxy mode switch must start the engine before opening Clash Help",
            app.container.vpnController.serviceRunning.value,
        )
        val expectedToast = app.getString(R.string.vpn_recovery_proxy_mode_enabled)
        assertTrue(
            "Expected toast '$expectedToast' to be shown",
            ShadowToast.showedToast(expectedToast),
        )
    }

    @Test
    fun `NetworkEditorScreen opens recovery dialog when VPN permission dialog is canceled`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = null,
                        onBack = {},
                    )
                }
            }
        }

        val saveAndEnableLabel = app.getString(R.string.editor_save_and_enable)
        waitForText(saveAndEnableLabel)
        composeRule.onNodeWithText(saveAndEnableLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, registry.launchedInputs.size)
        composeRule
            .onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(app.getString(R.string.vpn_recovery_open_settings))
            .assertIsDisplayed()
    }

    @Test
    fun `VpnGrantTrampolineActivity stays open for conflict recovery on RESULT_CANCELED and finishes on dismiss`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = true)
        val prepareIntent = Intent("com.easytier.test.VPN_PREPARE")
        ShadowVpnService.setPrepareResult(prepareIntent)

        val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java).setup()
        val activity = controller.get()
        val shadowActivity = Shadows.shadowOf(activity)
        val startedForResult = shadowActivity.nextStartedActivityForResult
        assertNotNull("Trampoline should launch VpnService.prepare intent", startedForResult)

        shadowActivity.receiveResult(startedForResult.intent, Activity.RESULT_CANCELED, null)
        composeRule.waitForIdle()

        assertFalse(
            "Trampoline must not silently finish on denial when showing recovery dialog",
            activity.isFinishing,
        )

        // Re-launching with non-conflict also stays open instead of silent finish
        controller.pause().stop().destroy()

        setActiveVpnTransport(app, active = false)
        val retryController = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java).setup()
        val retryActivity = retryController.get()
        val retryShadow = Shadows.shadowOf(retryActivity)
        val retryStarted = retryShadow.nextStartedActivityForResult
        assertNotNull(retryStarted)
        retryShadow.receiveResult(retryStarted.intent, Activity.RESULT_CANCELED, null)
        composeRule.waitForIdle()
        assertFalse(retryActivity.isFinishing)
        retryController.pause().stop().destroy()
    }

    @Test
    fun `NetworkEditorScreen Save and enable on invalid form blocks save without launching VPN permission`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val invalidStandalone =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "solo-dhcp",
                    networkingMethod = NetworkingMethod.Standalone,
                    dhcp = true,
                ),
            )
        runBlocking { app.container.networksRepository.save(invalidStandalone) }

        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_OK, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = invalidStandalone.id,
                        onBack = {},
                    )
                }
            }
        }

        val saveAndEnableLabel = app.getString(R.string.editor_save_and_enable)
        waitForText(saveAndEnableLabel)
        composeRule.onNodeWithText(saveAndEnableLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(
            "VpnService.prepare must not launch when form validation fails",
            0,
            registry.launchedInputs.size,
        )
    }

    @Test
    fun `resolveVpnRecoveryOnResume evaluates permission grant and competing VPN state`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()

        ShadowVpnService.setPrepareResult(null)
        assertEquals(
            VpnResumeRecoveryAction.RunPendingAction,
            resolveVpnRecoveryOnResume(app, vpnEnabled = true),
        )

        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        assertEquals(
            VpnResumeRecoveryAction.RunPendingAction,
            resolveVpnRecoveryOnResume(app, vpnEnabled = false),
        )

        setActiveVpnTransport(app, active = true)
        assertEquals(
            VpnResumeRecoveryAction.UpdateMode(VpnRecoveryMode.Conflict),
            resolveVpnRecoveryOnResume(app, vpnEnabled = true),
        )

        setActiveVpnTransport(app, active = false)
        assertEquals(
            VpnResumeRecoveryAction.UpdateMode(VpnRecoveryMode.Retry),
            resolveVpnRecoveryOnResume(app, vpnEnabled = true),
        )
    }

    @Test
    fun `rememberWithVpnPermission refreshes conflict dialog to Retry on ON_RESUME after disabling competing VPN`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        val fakeLifecycleOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle = registry
            }
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        var blockCount = 0
        val activityRegistry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner(activityRegistry),
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    val trigger =
                        rememberWithVpnPermission(
                            enabled = true,
                            onUseProxyMode = {},
                        ) {
                            blockCount++
                        }
                    Button(onClick = trigger) {
                        Text("Start VPN")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Start VPN").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()

        // Tap Open VPN settings, simulate leaving and disabling the competing VPN, then returning (ON_RESUME)
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            setActiveVpnTransport(app, active = false)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_retry_title)).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.vpn_recovery_conflict_title))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertEquals(0, blockCount)
    }

    @Test
    fun `rememberWithVpnPermission closes conflict dialog and runs block on ON_RESUME when permission is already granted`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        val fakeLifecycleOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle = registry
            }
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        var blockCount = 0
        val activityRegistry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner(activityRegistry),
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    val trigger =
                        rememberWithVpnPermission(
                            enabled = true,
                            onUseProxyMode = {},
                        ) {
                            blockCount++
                        }
                    Button(onClick = trigger) {
                        Text("Start VPN")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Start VPN").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            setActiveVpnTransport(app, active = false)
            ShadowVpnService.setPrepareResult(null)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertEquals(1, blockCount)
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.vpn_recovery_conflict_title))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.vpn_recovery_retry_title))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `VpnGrantTrampolineActivity refreshes conflict dialog on resume and runs pending start when granted`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val standaloneEnabled =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "trampoline-net",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                ).copy(enabled = true)
        runBlocking { app.container.networksRepository.save(standaloneEnabled) }

        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java).setup()
        val activity = controller.get()
        val shadowActivity = Shadows.shadowOf(activity)
        val startedForResult = shadowActivity.nextStartedActivityForResult
        assertNotNull(startedForResult)

        shadowActivity.receiveResult(startedForResult.intent, Activity.RESULT_CANCELED, null)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()

        // Tap Open VPN settings, disable competing VPN, return -> updates to Retry
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()
        controller.pause()
        setActiveVpnTransport(app, active = false)
        controller.resume()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_retry_title)).assertIsDisplayed()
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()

        // Second flow: permission already granted on resume -> starts service and finishes
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val grantController = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java).setup()
        val grantActivity = grantController.get()
        val grantShadow = Shadows.shadowOf(grantActivity)
        val grantStarted = grantShadow.nextStartedActivityForResult
        assertNotNull(grantStarted)

        grantShadow.receiveResult(grantStarted.intent, Activity.RESULT_CANCELED, null)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()

        grantController.pause()
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(null)
        grantController.resume()
        waitUntilMainIdle { grantActivity.isFinishing }
        assertTrue(app.container.vpnController.serviceRunning.value)
        grantController.pause().stop().destroy()
    }

    @Test
    fun `NetworkEditorScreen Proxy mode saves edits, enables network, starts engine, confirms, and opens Clash Help`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val existing =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "editor-solo",
                        networkingMethod = NetworkingMethod.Standalone,
                        dhcp = false,
                        virtualIpv4 = "10.144.144.2",
                    ),
                ).copy(enabled = false)
        runBlocking { app.container.networksRepository.save(existing) }

        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0
        var serviceRunningAtClashHelp = false

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = existing.id,
                        onBack = {},
                        onOpenClashHelp = {
                            serviceRunningAtClashHelp = app.container.vpnController.serviceRunning.value
                            openedClashHelp++
                        },
                    )
                }
            }
        }

        val saveAndEnableLabel = app.getString(R.string.editor_save_and_enable)
        waitForText(saveAndEnableLabel)
        composeRule.onNodeWithText(saveAndEnableLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()

        waitUntilMainIdle { openedClashHelp == 1 }
        val updatedSettings =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        val savedNetwork = runBlocking { app.container.networksRepository.get(existing.id) }
        assertFalse(updatedSettings.enableVpn)
        assertTrue(updatedSettings.enableSocks5)
        assertNotNull(savedNetwork)
        assertTrue("Edited network must be enabled after Proxy mode switch", savedNetwork!!.enabled)
        assertTrue(
            "Engine must be started before opening Clash Help",
            serviceRunningAtClashHelp,
        )
        val expectedToast = app.getString(R.string.vpn_recovery_proxy_mode_enabled)
        assertTrue(
            "Expected toast '$expectedToast' to be shown",
            ShadowToast.showedToast(expectedToast),
        )
    }

    @Test
    fun `NetworkEditorScreen Proxy mode stays on screen and skips Clash Help when startService fails`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        // PublicServer requires a physical network; active network only has TRANSPORT_VPN (no Wi-Fi/cell)
        val publicNet =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "editor-offline-public",
                        networkingMethod = NetworkingMethod.PublicServer,
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    ),
                ).copy(enabled = false)
        runBlocking { app.container.networksRepository.save(publicNet) }

        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworkEditorScreen(
                        container = app.container,
                        networkId = publicNet.id,
                        onBack = {},
                        onOpenClashHelp = { openedClashHelp++ },
                    )
                }
            }
        }

        val saveAndEnableLabel = app.getString(R.string.editor_save_and_enable)
        waitForText(saveAndEnableLabel)
        composeRule.onNodeWithText(saveAndEnableLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()
        waitForText(app.getString(R.string.error_no_network))

        assertEquals("Must not navigate to Clash Help when startService fails", 0, openedClashHelp)
        composeRule.onNodeWithText(app.getString(R.string.error_no_network)).assertIsDisplayed()
        assertFalse(app.container.vpnController.serviceRunning.value)
    }

    @Test
    fun `StatusScreen Proxy mode retries engine, shows confirmation, and opens Clash Help on success`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val standaloneEnabled =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "status-solo",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                ).copy(enabled = true)
        runBlocking {
            app.container.networksRepository.save(standaloneEnabled)
            app.container.engine.failInstance(standaloneEnabled.id, "previous failure")
        }

        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    StatusScreen(
                        container = app.container,
                        onOpenClashHelp = { openedClashHelp++ },
                    )
                }
            }
        }

        val retryLabel = app.getString(R.string.status_action_retry)
        waitForText(retryLabel)
        composeRule.onNodeWithText(retryLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()

        waitUntilMainIdle { openedClashHelp == 1 }
        val updatedSettings =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        assertFalse(updatedSettings.enableVpn)
        assertTrue(updatedSettings.enableSocks5)
        assertTrue(
            "StatusScreen proxy mode switch must retry/start the engine",
            app.container.vpnController.serviceRunning.value,
        )
        val expectedToast = app.getString(R.string.vpn_recovery_proxy_mode_enabled)
        assertTrue(
            "Expected toast '$expectedToast' to be shown",
            ShadowToast.showedToast(expectedToast),
        )
    }

    @Test
    fun `StatusScreen Proxy mode stays on screen and skips Clash Help when retry fails`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        // No enabled networks -> retry fails with error_no_enabled_networks
        runBlocking {
            app.container.engine.failInstance("failed-net", "previous failure")
        }
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    StatusScreen(
                        container = app.container,
                        onOpenClashHelp = { openedClashHelp++ },
                    )
                }
            }
        }

        val retryLabel = app.getString(R.string.status_action_retry)
        waitForText(retryLabel)
        composeRule.onNodeWithText(retryLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()
        waitForText(app.getString(R.string.error_no_enabled_networks))

        assertEquals("Must not navigate to Clash Help when retry fails", 0, openedClashHelp)
        composeRule.onNodeWithText(app.getString(R.string.error_no_enabled_networks)).assertIsDisplayed()
        assertFalse(app.container.vpnController.serviceRunning.value)
    }

    @Test
    fun `NetworksScreen Proxy mode stays on screen and skips Clash Help when startService fails`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val standaloneEnabled =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "networks-fail-net",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                ).copy(enabled = true)
        runBlocking { app.container.networksRepository.save(standaloneEnabled) }

        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var openedClashHelp = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    NetworksScreen(
                        container = app.container,
                        onCreateNetwork = {},
                        onEditNetwork = {},
                        onOpenStatus = {},
                        onOpenClashHelp = { openedClashHelp++ },
                    )
                }
            }
        }

        val toggleCd = app.getString(R.string.hero_service_cd)
        waitForContentDescription(toggleCd)
        composeRule.onNodeWithContentDescription(toggleCd).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()

        // Disable all networks before selecting Proxy mode so startService fails with error_no_enabled_networks
        runBlocking {
            app.container.networksRepository.save(standaloneEnabled.copy(enabled = false))
        }
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()
        waitForText(app.getString(R.string.error_no_enabled_networks))

        assertEquals("Must not navigate to Clash Help when startService fails", 0, openedClashHelp)
        composeRule.onNodeWithText(app.getString(R.string.error_no_enabled_networks)).assertIsDisplayed()
        assertFalse(app.container.vpnController.serviceRunning.value)
    }

    @Test
    fun `rememberProxyModeEnabledFeedback runs beforeFeedback before Toast and onOpenClashHelp`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val expectedMessage = app.getString(R.string.vpn_recovery_proxy_mode_enabled)
        val events = mutableListOf<String>()
        val snackbarMessages = mutableListOf<String>()

        composeRule.setContent {
            EasyTierTheme {
                val onProxyModeEnabled =
                    rememberProxyModeEnabledFeedback(
                        onOpenClashHelp = {
                            assertTrue(
                                "Toast must be shown before invoking onOpenClashHelp",
                                ShadowToast.showedToast(expectedMessage),
                            )
                            events += "clashHelp"
                        },
                        onShowSnackbar = { snackbarMessages += it },
                        beforeFeedback = {
                            assertFalse(
                                "beforeFeedback must run before showing Toast",
                                ShadowToast.showedToast(expectedMessage),
                            )
                            events += "beforeFeedback"
                        },
                    )
                Button(onClick = onProxyModeEnabled) {
                    Text("trigger-feedback")
                }
            }
        }

        composeRule.onNodeWithText("trigger-feedback").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("beforeFeedback", "clashHelp"), events)
        assertTrue(snackbarMessages.isEmpty())
        assertTrue(ShadowToast.showedToast(expectedMessage))
    }

    @Test
    fun `rememberProxyModeEnabledFeedback falls back to snackbar without Toast when onOpenClashHelp is null`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val expectedMessage = app.getString(R.string.vpn_recovery_proxy_mode_enabled)
        val events = mutableListOf<String>()
        val snackbarMessages = mutableListOf<String>()

        composeRule.setContent {
            EasyTierTheme {
                val onProxyModeEnabled =
                    rememberProxyModeEnabledFeedback(
                        onOpenClashHelp = null,
                        onShowSnackbar = { message ->
                            events += "snackbar"
                            snackbarMessages += message
                        },
                        beforeFeedback = { events += "beforeFeedback" },
                    )
                Button(onClick = onProxyModeEnabled) {
                    Text("trigger-snackbar-fallback")
                }
            }
        }

        composeRule.onNodeWithText("trigger-snackbar-fallback").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("beforeFeedback", "snackbar"), events)
        assertEquals(listOf(expectedMessage), snackbarMessages)
        assertFalse(ShadowToast.showedToast(expectedMessage))
    }

    @Test
    fun `switchToProxyModeAndStartEnabledNetworks disables VPN with SOCKS5 and passes only enabled networks`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
            val enabledNet =
                NetworksRepository
                    .newNetwork(
                        NetworkConfig(
                            networkName = "enabled-proxy-net",
                            networkingMethod = NetworkingMethod.Standalone,
                        ),
                    ).copy(enabled = true)
            val disabledNet =
                NetworksRepository
                    .newNetwork(
                        NetworkConfig(
                            networkName = "disabled-proxy-net",
                            networkingMethod = NetworkingMethod.Standalone,
                        ),
                    ).copy(enabled = false)
            app.container.networksRepository.save(enabledNet)
            app.container.networksRepository.save(disabledNet)

            var receivedIds: List<String> = emptyList()
            val error =
                app.container.switchToProxyModeAndStartEnabledNetworks { enabledNetworks ->
                    receivedIds = enabledNetworks.map { it.id }
                    "custom-start-error"
                }

            val updatedSettings =
                app.container.settingsRepository.settings
                    .first()
            assertFalse(updatedSettings.enableVpn)
            assertTrue(updatedSettings.enableSocks5)
            assertEquals(listOf(enabledNet.id), receivedIds)
            assertEquals("custom-start-error", error)
        }

    @Test
    fun `switchToProxyModeAndStartEnabledNetworks default starter starts service without marking used`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
            val enabledNet =
                NetworksRepository
                    .newNetwork(
                        NetworkConfig(
                            networkName = "default-starter-net",
                            networkingMethod = NetworkingMethod.Standalone,
                        ),
                    ).copy(enabled = true, lastUsedAt = 0L)
            app.container.networksRepository.save(enabledNet)

            val error = app.container.switchToProxyModeAndStartEnabledNetworks()

            assertNull(error)
            val updatedSettings =
                app.container.settingsRepository.settings
                    .first()
            assertFalse(updatedSettings.enableVpn)
            assertTrue(updatedSettings.enableSocks5)
            assertTrue(app.container.vpnController.serviceRunning.value)
            val persisted =
                app.container.networksRepository.networks
                    .first()
                    .first { it.id == enabledNet.id }
            assertEquals("Default starter must not call markUsed", 0L, persisted.lastUsedAt)
        }

    @Test
    fun `switchToProxyModeAndStartEnabledNetworks default starter returns error when no enabled networks`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<EasyTierApp>()

            val error = app.container.switchToProxyModeAndStartEnabledNetworks()

            assertEquals(app.getString(R.string.error_no_enabled_networks), error)
            assertFalse(app.container.vpnController.serviceRunning.value)
        }
}
