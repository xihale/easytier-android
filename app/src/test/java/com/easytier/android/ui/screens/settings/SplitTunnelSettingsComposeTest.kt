package com.easytier.android.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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

    @Test
    fun `Select all visible and Deselect all visible preserve hidden selected apps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // System Settings is selected, plus an uninstalled app; search will hide both
        var selectedApps by mutableStateOf(setOf("com.android.settings", "com.uninstalled.legacy"))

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
                    onReplaceApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        // Filter to only "Alpha" -> only com.alpha.bank is visible
        composeRule.onNode(hasSetTextAction()).performTextInput("Alpha")
        composeRule.waitForIdle()

        // Open overflow menu and click "Select all visible"
        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_select_all_visible))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            setOf("com.alpha.bank", "com.android.settings", "com.uninstalled.legacy"),
            selectedApps,
        )

        // Open overflow menu again -> item dynamically changes to "Deselect all visible"
        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_deselect_all_visible))
            .performClick()
        composeRule.waitForIdle()

        // Only com.alpha.bank is removed; hidden selections remain intact
        assertEquals(
            setOf("com.android.settings", "com.uninstalled.legacy"),
            selectedApps,
        )
    }

    @Test
    fun `Copy package list writes sorted packages to clipboard and shows snackbar`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        var selectedApps by mutableStateOf(setOf("com.gamma.mail", "com.alpha.bank"))

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_copy_packages))
            .performClick()
        composeRule.waitForIdle()

        val copiedText =
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertEquals("com.alpha.bank\ncom.gamma.mail", copiedText)
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.split_tunnel_copied_snackbar, 2, 2))
            .assertIsDisplayed()
    }

    @Test
    fun `Paste package list applies matched installed apps shows skipped count and supports Undo`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val initialSelection = setOf("com.alpha.bank")
        var selectedApps by mutableStateOf(initialSelection)

        clipboardManager.setPrimaryClip(
            ClipData.newPlainText(
                "packages",
                "com.beta.chat, com.gamma.mail; com.not.installed\n${context.packageName}",
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_paste_packages))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.beta.chat", "com.gamma.mail"), selectedApps)
        composeRule
            .onNodeWithText(
                context.resources.getQuantityString(
                    R.plurals.split_tunnel_pasted_with_skipped_snackbar,
                    2,
                    2,
                    2,
                ),
            ).assertIsDisplayed()

        // Tap Undo -> restores prior selection
        composeRule.onNodeWithText(context.getString(R.string.common_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(initialSelection, selectedApps)
    }

    @Test
    fun `Paste package list with invalid clipboard text shows snackbar without clearing selection`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val initialSelection = setOf("com.alpha.bank")
        var selectedApps by mutableStateOf(initialSelection)

        clipboardManager.setPrimaryClip(ClipData.newPlainText("invalid", "not valid package text"))

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_paste_packages))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(initialSelection, selectedApps)
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_paste_empty_snackbar))
            .assertIsDisplayed()
    }

    @Test
    fun `Copy from another network is disabled when copySources is empty`() {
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
                    onReplaceApps = {},
                    copySources = emptyList(),
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_copy_from_network))
            .assertIsNotEnabled()
    }

    @Test
    fun `Copy from another network applies chosen source apps and supports Undo`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialSelection = setOf("com.alpha.bank")
        var selectedApps by mutableStateOf(initialSelection)
        val sources =
            listOf(
                SplitTunnelCopySource(
                    id = "net-work",
                    title = "Office Mesh",
                    mode = SplitTunnelMode.Include,
                    apps = setOf("com.beta.chat", "com.gamma.mail"),
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    copySources = sources,
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_copy_from_network))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Office Mesh")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(setOf("com.beta.chat", "com.gamma.mail"), selectedApps)
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_copied_from_network_snackbar, "Office Mesh"))
            .assertIsDisplayed()

        // Tap Undo -> restores prior selection
        composeRule.onNodeWithText(context.getString(R.string.common_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(initialSelection, selectedApps)
    }
}
