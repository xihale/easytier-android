package com.easytier.android.ui.screens.settings

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.easytier.android.R
import com.easytier.android.data.store.AppSettings
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class VpnModeTransitionTest {
    @get:Rule
    val composeRule = createComposeRule()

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
    fun `handleVpnModeToggle prompts once on Xiaomi ROMs and always checks whitelist on others`() {
        var enabledCount = 0
        var requestedIntent: Intent? = null
        var disabledWithSocks5Count = 0
        var batteryDialogCount = 0

        // Enable when consent already granted (prepare returns null)
        handleVpnModeToggle(
            want = true,
            isIgnoringBatteryOptimizations = false,
            prepareVpn = { null },
            onEnableVpn = { enabledCount++ },
            onRequestVpnPermission = { requestedIntent = it },
            onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
            onShowBatteryDialog = { batteryDialogCount++ },
        )
        assertEquals(1, enabledCount)
        assertEquals(null, requestedIntent)

        // Disable when whitelisted -> direct switch
        handleVpnModeToggle(
            want = false,
            isIgnoringBatteryOptimizations = true,
            prepareVpn = { null },
            onEnableVpn = { enabledCount++ },
            onRequestVpnPermission = { requestedIntent = it },
            onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
            onShowBatteryDialog = { batteryDialogCount++ },
        )
        assertEquals(1, disabledWithSocks5Count)
        assertEquals(0, batteryDialogCount)

        // Disable on Xiaomi before first prompt -> shows dialog once
        handleVpnModeToggle(
            want = false,
            isIgnoringBatteryOptimizations = false,
            isCustomBatteryPolicyRom = true,
            batteryOptimizationPrompted = false,
            prepareVpn = { null },
            onEnableVpn = { enabledCount++ },
            onRequestVpnPermission = { requestedIntent = it },
            onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
            onShowBatteryDialog = { batteryDialogCount++ },
        )
        assertEquals(1, batteryDialogCount)

        // Disable on Xiaomi after first prompt -> switches directly without nagging
        handleVpnModeToggle(
            want = false,
            isIgnoringBatteryOptimizations = false,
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

        // Disable on non-Xiaomi ROM even if prompted before -> still shows dialog
        handleVpnModeToggle(
            want = false,
            isIgnoringBatteryOptimizations = false,
            isCustomBatteryPolicyRom = false,
            batteryOptimizationPrompted = true,
            prepareVpn = { null },
            onEnableVpn = { enabledCount++ },
            onRequestVpnPermission = { requestedIntent = it },
            onDisableVpnWithSocks5 = { disabledWithSocks5Count++ },
            onShowBatteryDialog = { batteryDialogCount++ },
        )
        assertEquals(2, batteryDialogCount)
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
}
