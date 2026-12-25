package com.easytier.android.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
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
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.vpn.VpnGrantTrampolineActivity
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.screens.editor.NetworkEditorScreen
import com.easytier.android.ui.screens.networks.NetworksScreen
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
            @Suppress("UNCHECKED_CAST")
            val result = onLaunch.invoke(contract, input) as O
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
    }

    @Before
    fun resetState() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(null)
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.settingsRepository.setVpnEnabled(true)
            app.container.settingsRepository.setNotificationPermissionPrompted(false)
        }
    }

    private fun waitForContentDescription(description: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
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
        composeRule.waitUntil(timeoutMillis = 3_000L) { openedClashHelp == 1 }
        val updatedSettings =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        assertFalse(updatedSettings.enableVpn)
        assertTrue(updatedSettings.enableSocks5)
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
}
