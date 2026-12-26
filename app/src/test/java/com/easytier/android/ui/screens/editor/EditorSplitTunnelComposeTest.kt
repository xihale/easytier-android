package com.easytier.android.ui.screens.editor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.screens.settings.SplitTunnelPicker
import com.easytier.android.ui.screens.settings.loadAppLabels
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    qualifiers = "w411dp-h891dp-xhdpi",
    shadows = [EditorSplitTunnelComposeTest.TrackingPackageManagerShadow::class],
)
class EditorSplitTunnelComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        TrackingPackageManagerShadow.reset()
    }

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
    fun `loadAppLabels resolves installed labels falls back on missing or blank and skips getInstalledApplications`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            installFakeApp(context, "com.alpha.app", "Alpha App")
            installFakeApp(context, "com.blank.app", "   ")
            TrackingPackageManagerShadow.reset()

            assertEquals(emptyMap<String, String>(), loadAppLabels(context, emptyList()))
            assertEquals(0, TrackingPackageManagerShadow.applicationInfoRequests.size)
            assertEquals(0, TrackingPackageManagerShadow.installedApplicationsCalls.get())

            val resolved =
                loadAppLabels(
                    context,
                    listOf("com.alpha.app", "com.missing.app", "com.blank.app", "com.alpha.app"),
                )

            assertEquals(
                mapOf(
                    "com.alpha.app" to "Alpha App",
                    "com.missing.app" to "com.missing.app",
                    "com.blank.app" to "com.blank.app",
                ),
                resolved,
            )
            assertEquals(
                listOf("com.alpha.app", "com.missing.app", "com.blank.app"),
                TrackingPackageManagerShadow.applicationInfoRequests.toList(),
            )
            assertEquals(0, TrackingPackageManagerShadow.installedApplicationsCalls.get())
        }

    @Test
    fun `SplitTunnelEditorSection limits PackageManager lookups to 3 preview apps and updates when selectedApps changes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installFakeApp(context, "com.a.first", "First App")
        installFakeApp(context, "com.b.second", "Second App")
        installFakeApp(context, "com.c.third", "Third App")
        installFakeApp(context, "com.d.fourth", "Fourth App")
        installFakeApp(context, "com.e.fifth", "Fifth App")
        installFakeApp(context, "com.0.zero", "Zero App")
        TrackingPackageManagerShadow.reset()

        var selectedApps by mutableStateOf(
            setOf("com.e.fifth", "com.b.second", "com.a.first", "com.d.fourth", "com.c.third"),
        )

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override =
                                    SplitTunnelOverride(
                                        mode = SplitTunnelMode.Exclude,
                                        apps = selectedApps,
                                    ),
                            ),
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("First App").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        assertEquals(0, TrackingPackageManagerShadow.installedApplicationsCalls.get())
        assertEquals(
            listOf("com.a.first", "com.b.second", "com.c.third"),
            TrackingPackageManagerShadow.applicationInfoRequests.toList(),
        )
        composeRule.onNodeWithText("First App").assertIsDisplayed()
        composeRule.onNodeWithText("Second App").assertIsDisplayed()
        composeRule.onNodeWithText("Third App").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_more_apps, 2)).assertIsDisplayed()

        // Updating selectedApps with a new top-3 package re-runs targeted resolution immediately
        TrackingPackageManagerShadow.reset()
        selectedApps = selectedApps + "com.0.zero"
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Zero App").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        assertEquals(0, TrackingPackageManagerShadow.installedApplicationsCalls.get())
        assertEquals(
            listOf("com.0.zero", "com.a.first", "com.b.second"),
            TrackingPackageManagerShadow.applicationInfoRequests.toList(),
        )
        composeRule.onNodeWithText("Zero App").assertIsDisplayed()
        composeRule.onNodeWithText("First App").assertIsDisplayed()
        composeRule.onNodeWithText("Second App").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_more_apps, 3)).assertIsDisplayed()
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

    private fun installFakeApp(
        context: Context,
        packageName: String,
        label: String,
    ) {
        val appInfo =
            ApplicationInfo().apply {
                this.packageName = packageName
                nonLocalizedLabel = label
            }
        val packageInfo =
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo = appInfo
            }
        Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
    }

    @Implements(className = "android.app.ApplicationPackageManager")
    class TrackingPackageManagerShadow : ShadowApplicationPackageManager() {
        @Implementation
        override fun getApplicationInfo(
            packageName: String,
            flags: Int,
        ): ApplicationInfo {
            applicationInfoRequests += packageName
            return super.getApplicationInfo(packageName, flags)
        }

        @Implementation
        override fun getInstalledApplications(flags: Int): MutableList<ApplicationInfo> {
            installedApplicationsCalls.incrementAndGet()
            return super.getInstalledApplications(flags)
        }

        companion object {
            val applicationInfoRequests = CopyOnWriteArrayList<String>()
            val installedApplicationsCalls = AtomicInteger(0)

            fun reset() {
                applicationInfoRequests.clear()
                installedApplicationsCalls.set(0)
            }
        }
    }
}
