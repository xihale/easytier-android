package com.easytier.android.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class SplitTunnelPickerComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleInstalledApps =
        listOf(
            InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
            InstalledAppItem("com.beta.chat", "Beta Chat", isSystemApp = false),
            InstalledAppItem("com.gamma.mail", "Gamma Mail", isSystemApp = false),
        )

    private fun setClipboardText(text: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(ClipboardManager::class.java)
        clipboardManager.setPrimaryClip(ClipData.newPlainText("test", text))
    }

    @Test
    fun `bulk toggle all visible shows undo snackbar and restores previous apps on undo`() {
        var selectedApps by mutableStateOf(setOf("com.alpha.bank"))

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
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
                    installedAppsLoader = { sampleInstalledApps },
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Select all visible").performClick()
        composeRule.waitForIdle()

        assertEquals(
            setOf("com.alpha.bank", "com.beta.chat", "com.gamma.mail"),
            selectedApps,
        )
        composeRule.onNodeWithText("Selected 2 apps").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.alpha.bank"), selectedApps)

        // Select all, then test Deselect all visible + Undo
        selectedApps = setOf("com.alpha.bank", "com.beta.chat", "com.gamma.mail")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Deselect all visible").performClick()
        composeRule.waitForIdle()

        assertEquals(emptySet<String>(), selectedApps)
        composeRule.onNodeWithText("Deselected 3 apps").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(
            setOf("com.alpha.bank", "com.beta.chat", "com.gamma.mail"),
            selectedApps,
        )
    }

    @Test
    fun `paste packages counts malformed and uninstalled tokens in skipped total and supports undo`() {
        var selectedApps by mutableStateOf(setOf("com.gamma.mail"))
        setClipboardText(
            """
            com.alpha.bank
            com.missing.app
            not_a_package
            https://example.com
            not_a_package
            """.trimIndent(),
        )

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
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
                    installedAppsLoader = { sampleInstalledApps },
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Paste package list").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.alpha.bank"), selectedApps)
        // 1 uninstalled (com.missing.app) + 2 distinct malformed (not_a_package, https://example.com) = 3 skipped
        composeRule.onNodeWithText("Pasted 1 app (3 skipped)").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.gamma.mail"), selectedApps)
    }

    @Test
    fun `paste packages with only malformed tokens shows empty notice without mutating selection`() {
        var selectedApps by mutableStateOf(setOf("com.gamma.mail"))
        setClipboardText("not_a_package 12345 https://example.com")

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
                    mode = SplitTunnelMode.Exclude,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = true,
                    onSelectMode = {},
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    onBack = {},
                    installedAppsLoader = { sampleInstalledApps },
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Paste package list").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("com.gamma.mail"), selectedApps)
        composeRule.onNodeWithText("No valid package names in clipboard").assertIsDisplayed()
    }

    @Test
    fun `copy from network syncs mode filters installed apps and restores both on undo`() {
        val selfPackage = ApplicationProvider.getApplicationContext<Context>().packageName
        var mode by mutableStateOf<SplitTunnelMode?>(SplitTunnelMode.Exclude)
        var selectedApps by mutableStateOf(setOf("com.gamma.mail"))
        val copySources =
            listOf(
                SplitTunnelCopySource(
                    id = "office",
                    title = "Office Mesh",
                    mode = SplitTunnelMode.Include,
                    apps = setOf("com.alpha.bank", "com.uninstalled.app", selfPackage),
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
                    mode = mode,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = { mode = it },
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    copySources = copySources,
                    onBack = {},
                    installedAppsLoader = { sampleInstalledApps },
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Copy from another network").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Office Mesh").performClick()
        composeRule.waitForIdle()

        assertEquals(SplitTunnelMode.Include, mode)
        assertEquals(setOf("com.alpha.bank"), selectedApps)
        composeRule.onNodeWithText("Copied app list from Office Mesh").assertIsDisplayed()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(SplitTunnelMode.Exclude, mode)
        assertEquals(setOf("com.gamma.mail"), selectedApps)
    }

    @Test
    fun `copy from network falls back to excluding self package while installed apps are still loading`() {
        val selfPackage = ApplicationProvider.getApplicationContext<Context>().packageName
        val pendingApps = CompletableDeferred<List<InstalledAppItem>>()
        var mode by mutableStateOf<SplitTunnelMode?>(SplitTunnelMode.Exclude)
        var selectedApps by mutableStateOf(setOf("com.gamma.mail"))
        val copySources =
            listOf(
                SplitTunnelCopySource(
                    id = "office",
                    title = "Office Mesh",
                    mode = SplitTunnelMode.Include,
                    apps = setOf("com.alpha.bank", "com.not.yet.verified", selfPackage),
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
                    mode = mode,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = false,
                    onSelectMode = { mode = it },
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    copySources = copySources,
                    onBack = {},
                    installedAppsLoader = { pendingApps.await() },
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Copy from another network").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Office Mesh").performClick()
        composeRule.waitForIdle()

        assertEquals(SplitTunnelMode.Include, mode)
        assertEquals(setOf("com.alpha.bank", "com.not.yet.verified"), selectedApps)
    }

    @Test
    fun `active vpn appends live rebuild notice to all bulk action snackbars while keeping undo`() {
        var mode by mutableStateOf<SplitTunnelMode?>(SplitTunnelMode.Exclude)
        var selectedApps by mutableStateOf(setOf("com.alpha.bank"))
        val copySources =
            listOf(
                SplitTunnelCopySource(
                    id = "office",
                    title = "Office Mesh",
                    mode = SplitTunnelMode.Include,
                    apps = setOf("com.beta.chat"),
                ),
            )

        setClipboardText("com.gamma.mail")

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = "Split tunneling",
                    mode = mode,
                    selectedApps = selectedApps,
                    vpnEnabled = true,
                    isVpnServiceRunning = true,
                    onSelectMode = { mode = it },
                    onToggleApp = {},
                    onClearApps = { selectedApps = emptySet() },
                    onRestoreApps = { selectedApps = it },
                    onReplaceApps = { selectedApps = it },
                    copySources = copySources,
                    onBack = {},
                    installedAppsLoader = { sampleInstalledApps },
                )
            }
        }

        composeRule.waitForIdle()

        // 1. Bulk toggle visible
        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Select all visible").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Selected 2 apps · VPN will refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("com.alpha.bank"), selectedApps)

        // 2. Paste packages
        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Paste package list").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pasted 1 app · VPN will refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("com.alpha.bank"), selectedApps)

        // 3. Copy from network
        composeRule.onNodeWithTag("split_tunnel_more_button").performClick()
        composeRule.onNodeWithText("Copy from another network").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Office Mesh").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copied app list from Office Mesh · VPN will refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(SplitTunnelMode.Exclude, mode)
        assertEquals(setOf("com.alpha.bank"), selectedApps)

        // 4. Clear apps
        composeRule.onNodeWithText("Clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cleared selected apps · VPN will refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("com.alpha.bank"), selectedApps)
    }
}
