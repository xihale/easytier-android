package com.easytier.android.ui.screens.editor

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.screens.settings.SplitTunnelPicker
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class EditorSplitTunnelComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SplitTunnelEditorSection shows global default summary and reveals app selection for include and exclude`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var overrideState by mutableStateOf<SplitTunnelOverride?>(null)
        var pickerOpened = false

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override = overrideState,
                                globalMode = SplitTunnelMode.Exclude,
                                globalApps = setOf("com.bank.app", "com.chat.app"),
                                onSelectMode = { mode ->
                                    overrideState =
                                        if (mode == null) {
                                            null
                                        } else {
                                            SplitTunnelOverride(
                                                mode = mode,
                                                apps = overrideState?.apps ?: setOf("com.work.mail"),
                                            )
                                        }
                                },
                                onOpenPicker = { pickerOpened = true },
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val globalLabel = context.getString(R.string.split_tunnel_mode_global)
        val globalSummary = context.getString(R.string.settings_split_tunnel_summary_exclude, 2)
        val includeLabel = context.getString(R.string.split_tunnel_mode_include)
        val chooseAppsLabel = context.getString(R.string.split_tunnel_choose_apps)

        composeRule.onNodeWithText(globalLabel).assertIsDisplayed()
        composeRule.onNodeWithText(globalSummary).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_self_excluded_footnote)).assertIsDisplayed()

        composeRule.onNodeWithText(includeLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(SplitTunnelMode.Include, overrideState?.mode)
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_selected_apps)).assertIsDisplayed()
        composeRule.onNodeWithText(chooseAppsLabel).assertIsDisplayed()
        composeRule.onNodeWithText("com.work.mail").assertIsDisplayed()

        composeRule.onNodeWithText(chooseAppsLabel).performClick()
        composeRule.waitForIdle()
        assertTrue(pickerOpened)
    }

    @Test
    fun `SplitTunnelEditorSection displays empty include warning and multi-network conflict notice`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override = SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = emptySet()),
                                conflictingEnabledNetworkNames = listOf("corp-vpn"),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_include_empty_warn))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.split_tunnel_multi_network_notice, "corp-vpn"))
            .assertIsDisplayed()
    }

    @Test
    fun `SplitTunnelPicker with allowUseGlobalDefault renders global default option and selects null`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var selectedMode by mutableStateOf<SplitTunnelMode?>(SplitTunnelMode.Exclude)

        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = selectedMode,
                    selectedApps = setOf("com.example.app"),
                    allowUseGlobalDefault = true,
                    globalDefaultSummary = context.getString(R.string.settings_split_tunnel_summary_exclude, 1),
                    onSelectMode = { selectedMode = it },
                    onToggleApp = {},
                    onClearApps = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val globalLabel = context.getString(R.string.split_tunnel_mode_global)
        composeRule.onNodeWithText(globalLabel).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_mode_off)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_mode_exclude)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_mode_include)).assertIsDisplayed()

        composeRule.onNodeWithText(globalLabel).performClick()
        composeRule.waitForIdle()
        assertNull(selectedMode)
    }
}
