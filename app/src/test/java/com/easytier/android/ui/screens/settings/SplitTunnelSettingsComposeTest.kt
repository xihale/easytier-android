package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SplitTunnelSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleApps =
        listOf(
            InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
            InstalledAppItem("com.beta.chat", "Beta Chat", isSystemApp = false),
            InstalledAppItem("com.gamma.mail", "Gamma Mail", isSystemApp = false),
            InstalledAppItem("com.android.settings", "System Settings", isSystemApp = true),
        )

    @Test
    fun `splitTunnelSummarySubtitle reflects inactive VPN mode in English`() {
        var vpnOnExclude = ""
        var vpnOffOff = ""
        var vpnOffExclude = ""
        var vpnOffIncludeEmpty = ""

        composeRule.setContent {
            EasyTierTheme {
                vpnOnExclude =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = true,
                            splitTunnelMode = SplitTunnelMode.Exclude,
                            splitTunnelApps = setOf("com.alpha.bank", "com.beta.chat"),
                        ),
                    )
                vpnOffOff =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = false,
                            splitTunnelMode = SplitTunnelMode.Off,
                        ),
                    )
                vpnOffExclude =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = false,
                            splitTunnelMode = SplitTunnelMode.Exclude,
                            splitTunnelApps = setOf("com.alpha.bank", "com.beta.chat"),
                        ),
                    )
                vpnOffIncludeEmpty =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = false,
                            splitTunnelMode = SplitTunnelMode.Include,
                            splitTunnelApps = emptySet(),
                        ),
                    )
            }
        }
        composeRule.waitForIdle()

        assertEquals("Exclude · 2 apps", vpnOnExclude)
        assertEquals("Inactive (VPN mode off)", vpnOffOff)
        assertEquals("Inactive (VPN mode off) · Exclude · 2 apps", vpnOffExclude)
        assertEquals("Inactive (VPN mode off)", vpnOffIncludeEmpty)
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
    fun `splitTunnelSummarySubtitle reflects inactive VPN mode in Chinese`() {
        var vpnOffOff = ""
        var vpnOffInclude = ""

        composeRule.setContent {
            EasyTierTheme {
                vpnOffOff =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = false,
                            splitTunnelMode = SplitTunnelMode.Off,
                        ),
                    )
                vpnOffInclude =
                    splitTunnelSummarySubtitle(
                        AppSettings(
                            enableVpn = false,
                            splitTunnelMode = SplitTunnelMode.Include,
                            splitTunnelApps = setOf("com.alpha.bank"),
                        ),
                    )
            }
        }
        composeRule.waitForIdle()

        assertEquals("未生效（VPN 模式已关闭）", vpnOffOff)
        assertEquals("未生效（VPN 模式已关闭）· 仅代理所选 · 1 个应用", vpnOffInclude)
    }

    @Test
    fun `SplitTunnelPicker shows VPN-off banner without blocking app selection`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var selectedApps by mutableStateOf(emptySet<String>())

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = false,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = { pkg ->
                        selectedApps = if (pkg in selectedApps) selectedApps - pkg else selectedApps + pkg
                    },
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_vpn_off_banner))
            .assertIsDisplayed()

        // User can still toggle apps while VPN mode is off
        composeRule.onNodeWithText("Alpha Bank").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("com.alpha.bank"), selectedApps)
    }

    @Test
    fun `toggling an app checkbox preserves initial row order without teleporting`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var selectedApps by mutableStateOf(setOf("com.alpha.bank"))

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = { pkg ->
                        selectedApps = if (pkg in selectedApps) selectedApps - pkg else selectedApps + pkg
                    },
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        val betaBefore = composeRule.onNodeWithText("Beta Chat").getUnclippedBoundsInRoot().top
        val gammaBefore = composeRule.onNodeWithText("Gamma Mail").getUnclippedBoundsInRoot().top
        assertTrue("Expected Beta Chat above Gamma Mail initially", betaBefore < gammaBefore)

        // Toggling Gamma Mail must select it immediately without moving it above Beta Chat
        composeRule.onNodeWithText("Gamma Mail").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.alpha.bank", "com.gamma.mail"), selectedApps)
        val betaAfter = composeRule.onNodeWithText("Beta Chat").getUnclippedBoundsInRoot().top
        val gammaAfter = composeRule.onNodeWithText("Gamma Mail").getUnclippedBoundsInRoot().top
        assertTrue("Expected Gamma Mail to remain below Beta Chat after toggle", betaAfter < gammaAfter)
    }

    @Test
    fun `editing while VPN mode and service are active displays live-rebuild notice`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var selectedApps by mutableStateOf(emptySet<String>())

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = true,
                    onSelectMode = {},
                    onToggleApp = { pkg ->
                        selectedApps = if (pkg in selectedApps) selectedApps - pkg else selectedApps + pkg
                    },
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Alpha Bank").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_live_rebuild_notice))
            .assertIsDisplayed()
    }

    @Test
    fun `Clear empties selection and Undo snackbar restores full prior selection including uninstalled apps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialSelection = setOf("com.alpha.bank", "com.uninstalled.legacy")
        var selectedApps by mutableStateOf(initialSelection)

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = { pkg ->
                        selectedApps = if (pkg in selectedApps) selectedApps - pkg else selectedApps + pkg
                    },
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        // Displayed count excludes uninstalled package (only 1 installed app selected)
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_selected_count, 1))
            .assertIsDisplayed()

        // Tap Clear
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals(emptySet<String>(), selectedApps)

        // Undo snackbar appears and restores the full prior selection
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_cleared_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(initialSelection, selectedApps)
    }

    @Test
    fun `empty state shows keyword-only hint when System apps filter is already enabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = emptySet(),
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = {},
                    onRestoreApps = {},
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        // Type a non-matching query while showSystemApps is false
        composeRule
            .onNode(hasSetTextAction())
            .performTextInput("zzz-no-such-app")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_empty_hint))
            .assertIsDisplayed()

        // Enable System apps filter -> hint switches to keyword-only
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_show_system)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_empty_hint_with_system))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_empty_hint))
            .assertDoesNotExist()
    }
}
