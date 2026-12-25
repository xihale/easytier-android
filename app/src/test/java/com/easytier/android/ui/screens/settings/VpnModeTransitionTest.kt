package com.easytier.android.ui.screens.settings

import android.app.Activity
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.store.AppSettings
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.BackgroundPermission
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class VpnModeTransitionTest {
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
    fun resetVpnState() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(null)
    }

    @Test
    fun `vpnModeSubtitle renders VPN on, active SOCKS5 port, and no-SOCKS5 warning in English`() {
        var onText = ""
        var offSocksText = ""
        var offNoSocksText = ""

        composeRule.setContent {
            EasyTierTheme {
                onText = vpnModeSubtitle(AppSettings(enableVpn = true, enableSocks5 = false, socks5Port = 1080))
                offSocksText = vpnModeSubtitle(AppSettings(enableVpn = false, enableSocks5 = true, socks5Port = 2080))
                offNoSocksText = vpnModeSubtitle(AppSettings(enableVpn = false, enableSocks5 = false, socks5Port = 2080))
            }
        }
        composeRule.waitForIdle()

        assertEquals("Route virtual subnets through Android VPN", onText)
        assertEquals("Engine-only mode · SOCKS5 proxy on 127.0.0.1:2080", offSocksText)
        assertEquals("Engine-only mode, SOCKS5 is off (no local traffic entry)", offNoSocksText)
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
    fun `vpnModeSubtitle renders localized Chinese strings for all states`() {
        var onText = ""
        var offSocksText = ""
        var offNoSocksText = ""

        composeRule.setContent {
            EasyTierTheme {
                onText = vpnModeSubtitle(AppSettings(enableVpn = true, enableSocks5 = false, socks5Port = 1080))
                offSocksText = vpnModeSubtitle(AppSettings(enableVpn = false, enableSocks5 = true, socks5Port = 1080))
                offNoSocksText = vpnModeSubtitle(AppSettings(enableVpn = false, enableSocks5 = false, socks5Port = 1080))
            }
        }
        composeRule.waitForIdle()

        assertEquals("通过系统 VPN 接管虚拟网段流量", onText)
        assertEquals("仅引擎运行 · SOCKS5 代理 127.0.0.1:1080", offSocksText)
        assertEquals("仅引擎运行，SOCKS5 已关闭（无本地流量入口）", offNoSocksText)
    }

    @Test
    fun `handleVpnModeToggle prompts once on Xiaomi ROMs and skips battery query when gated`() =
        runTest {
            var enabledCount = 0
            var requestedIntent: Intent? = null
            var disabledWithSocks5Count = 0
            var batteryDialogCount = 0
            var batteryCheckCalls = 0
            var prepareVpnCalls = 0

            // Enable when consent already granted (prepare returns null) -> must NOT query battery optimization
            handleVpnModeToggle(
                want = true,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    false
                },
                prepareVpn = {
                    prepareVpnCalls++
                    null
                },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(1, enabledCount)
            assertEquals(null, requestedIntent)
            assertEquals(1, prepareVpnCalls)
            assertEquals(0, batteryCheckCalls)

            // Enable when consent needed (prepare returns Intent) -> must NOT query battery optimization
            val consentIntent = Intent("com.easytier.test.VPN_CONSENT")
            handleVpnModeToggle(
                want = true,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    false
                },
                prepareVpn = {
                    prepareVpnCalls++
                    consentIntent
                },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(1, enabledCount)
            assertSame(consentIntent, requestedIntent)
            assertEquals(2, prepareVpnCalls)
            assertEquals(0, batteryCheckCalls)

            // Disable when whitelisted -> direct switch
            handleVpnModeToggle(
                want = false,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    true
                },
                prepareVpn = {
                    prepareVpnCalls++
                    null
                },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(1, disabledWithSocks5Count)
            assertEquals(0, batteryDialogCount)
            assertEquals(1, batteryCheckCalls)
            assertEquals(2, prepareVpnCalls)

            // Disable on Xiaomi before first prompt -> queries once and shows dialog
            handleVpnModeToggle(
                want = false,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    false
                },
                isCustomBatteryPolicyRom = true,
                batteryOptimizationPrompted = false,
                prepareVpn = { null },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(1, batteryDialogCount)
            assertEquals(2, batteryCheckCalls)

            // Disable on Xiaomi after first prompt -> switches directly WITHOUT calling battery query
            handleVpnModeToggle(
                want = false,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    false
                },
                isCustomBatteryPolicyRom = true,
                batteryOptimizationPrompted = true,
                prepareVpn = { null },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(2, disabledWithSocks5Count)
            assertEquals(1, batteryDialogCount)
            assertEquals(2, batteryCheckCalls)

            // Disable on non-Xiaomi ROM even if prompted before -> still queries and shows dialog
            handleVpnModeToggle(
                want = false,
                isIgnoringBatteryOptimizations = {
                    batteryCheckCalls++
                    false
                },
                isCustomBatteryPolicyRom = false,
                batteryOptimizationPrompted = true,
                prepareVpn = { null },
                onEnableVpn = { enabledCount++ },
                onRequestVpnPermission = { requestedIntent = it },
                onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
                onShowBatteryDialog = { batteryDialogCount++ },
            )
            assertEquals(2, batteryDialogCount)
            assertEquals(3, batteryCheckCalls)
        }

    @Test
    fun `isIgnoringBatteryOptimizationsAsync runs on injected dispatcher with applicationContext`() =
        runTest {
            val baseAppContext = ApplicationProvider.getApplicationContext<Context>()
            val queryThreadName = AtomicReference<String?>(null)
            val appContextWrapper =
                object : ContextWrapper(baseAppContext) {
                    override fun getSystemService(name: String): Any? {
                        if (name == Context.POWER_SERVICE) {
                            queryThreadName.set(Thread.currentThread().name)
                        }
                        return super.getSystemService(name)
                    }
                }
            val fakeActivityContext =
                object : ContextWrapper(baseAppContext) {
                    override fun getApplicationContext(): Context = appContextWrapper

                    override fun getSystemService(name: String): Any? =
                        error("Activity context must not be queried on background dispatcher")
                }

            val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "battery-check-io") }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            try {
                BackgroundPermission.isIgnoringBatteryOptimizationsAsync(
                    context = fakeActivityContext,
                    dispatcher = ioDispatcher,
                )
            } finally {
                ioDispatcher.close()
                ioExecutor.shutdownNow()
            }

            val actualThread = queryThreadName.get().orEmpty()
            assertTrue(
                "Expected battery query on battery-check-io thread, got $actualThread",
                actualThread.startsWith("battery-check-io"),
            )
        }

    @Test
    fun `handleVpnPermissionResult enables only on RESULT_OK and notifies on denial`() {
        var enabled = 0
        var denied = 0

        // Denied consent does not enable VPN and triggers denied callback
        val pendingAfterDeny =
            handleVpnPermissionResult(
                pendingVpnEnable = true,
                resultCode = Activity.RESULT_CANCELED,
                onEnableVpn = { enabled++ },
                onPermissionDenied = { denied++ },
            )
        assertFalse(pendingAfterDeny)
        assertEquals(0, enabled)
        assertEquals(1, denied)

        // Approved consent enables VPN
        val pendingAfterApprove =
            handleVpnPermissionResult(
                pendingVpnEnable = true,
                resultCode = Activity.RESULT_OK,
                onEnableVpn = { enabled++ },
                onPermissionDenied = { denied++ },
            )
        assertFalse(pendingAfterApprove)
        assertEquals(1, enabled)
        assertEquals(1, denied)

        // Stale callback when not pending is ignored
        val pendingWhenIdle =
            handleVpnPermissionResult(
                pendingVpnEnable = false,
                resultCode = Activity.RESULT_OK,
                onEnableVpn = { enabled++ },
                onPermissionDenied = { denied++ },
            )
        assertFalse(pendingWhenIdle)
        assertEquals(1, enabled)
        assertEquals(1, denied)
    }

    @Test
    fun `SettingsScreen opens conflict recovery dialog on VPN enable denial and launches settings or Clash help`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking { app.container.settingsRepository.disableVpnWithSocks5() }
        setActiveVpnTransport(app, active = true)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }
        var clashHelpOpened = 0

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    SettingsScreen(
                        onOpenClashHelp = { clashHelpOpened++ },
                    )
                }
            }
        }

        val vpnModeLabel = app.getString(R.string.settings_vpn_mode)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(vpnModeLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(vpnModeLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, registry.launchedInputs.size)
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_conflict_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_open_settings)).performClick()
        composeRule.waitForIdle()
        val settingsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_VPN_SETTINGS, settingsIntent?.action)

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_proxy_mode_title)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clashHelpOpened)
        val settingsAfter =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        assertFalse(settingsAfter.enableVpn)
        assertTrue(settingsAfter.enableSocks5)
    }

    @Test
    fun `SettingsScreen opens retry recovery dialog when no other VPN is active and enables on retry`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking { app.container.settingsRepository.disableVpnWithSocks5() }
        setActiveVpnTransport(app, active = false)
        ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

        var nextResultCode = Activity.RESULT_CANCELED
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(nextResultCode, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    SettingsScreen()
                }
            }
        }

        val vpnModeLabel = app.getString(R.string.settings_vpn_mode)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(vpnModeLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(vpnModeLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_retry_title)).assertIsDisplayed()

        nextResultCode = Activity.RESULT_OK
        composeRule.onNodeWithText(app.getString(R.string.vpn_recovery_try_again)).performClick()
        composeRule.waitForIdle()
        assertEquals(2, registry.launchedInputs.size)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
                    .enableVpn
            }
        }
        assertTrue(
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
                    .enableVpn
            },
        )
    }
}
