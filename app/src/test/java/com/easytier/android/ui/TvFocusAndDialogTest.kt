package com.easytier.android.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.components.SettingRow
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.VpnPermissionRecoveryDialog
import com.easytier.android.ui.components.VpnRecoveryMode
import com.easytier.android.ui.screens.networks.AddNetworkSheet
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class TvFocusAndDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun vpnPermissionRecoveryDialogRequestsInitialFocusOnTv() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)

        var retried = false
        var dismissed = false

        composeRule.setContent {
            EasyTierTheme {
                VpnPermissionRecoveryDialog(
                    mode = VpnRecoveryMode.Retry,
                    onDismiss = { dismissed = true },
                    onRetry = { retried = true },
                    onOpenVpnSettings = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("vpn_recovery_primary_button")
            .assertIsDisplayed()
            .assertIsFocused()
            .performClick()

        assertTrue(retried)
        assertFalse(dismissed)
    }

    @Test
    fun addNetworkSheetRoutesQrClickToFallbackWhenCameraUnavailable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scanQrLabel = context.getString(R.string.networks_add_scan_qr)
        val importUrlLabel = context.getString(R.string.networks_add_import_url)
        val pasteTomlLabel = context.getString(R.string.networks_add_paste_toml)

        var scanQrCalled = false
        var cameraUnavailableCalled = false
        var importUrlCalled = false
        var pasteTomlCalled = false

        composeRule.setContent {
            EasyTierTheme {
                AddNetworkSheet(
                    onDismiss = {},
                    isCameraAvailable = false,
                    onCameraUnavailable = { cameraUnavailableCalled = true },
                    onScanQr = { scanQrCalled = true },
                    onImportFile = {},
                    onImportUrl = { importUrlCalled = true },
                    onCreateManual = {},
                    onPasteToml = { pasteTomlCalled = true },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(scanQrLabel).performClick()
        assertFalse(scanQrCalled)
        assertTrue(cameraUnavailableCalled)

        composeRule.onNodeWithText(importUrlLabel).performClick()
        assertTrue(importUrlCalled)

        composeRule.onNodeWithText(pasteTomlLabel).performClick()
        assertTrue(pasteTomlCalled)
    }

    @Test
    fun settingRowAndSwitchRowRemainInteractiveWithDpadFocusRing() {
        var rowClicked = false
        var switchValue = false

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    SettingRow(
                        title = "Server Node",
                        subtitle = "tcp://example.com:11010",
                        onClick = { rowClicked = true },
                    )
                    SwitchRow(
                        title = "Auto Connect",
                        checked = switchValue,
                        onCheckedChange = { switchValue = it },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Server Node").performClick()
        composeRule.onNodeWithText("Auto Connect").performClick()

        assertTrue(rowClicked)
        assertTrue(switchValue)
    }
}
