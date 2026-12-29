package com.easytier.android.ui.screens.editor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.screens.settings.InstalledAppItem
import com.easytier.android.ui.screens.settings.SplitTunnelPicker
import com.easytier.android.ui.screens.settings.loadInstalledApps
import com.easytier.android.ui.screens.settings.loadInstalledAppsForPackages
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
import kotlin.math.abs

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
        val globalSummary =
            context.resources.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 2, 2)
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
    fun `loadInstalledAppsForPackages resolves labels falls back on blank skips missing deduplicates and skips getInstalledApplications`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            installFakeApp(context, "com.alpha.app", "Alpha App")
            installFakeApp(context, "com.blank.app", "   ")
            TrackingPackageManagerShadow.reset()

            assertEquals(emptyList<InstalledAppItem>(), loadInstalledAppsForPackages(context, emptyList()))
            assertEquals(0, TrackingPackageManagerShadow.applicationInfoRequests.size)
            assertEquals(0, TrackingPackageManagerShadow.installedApplicationsCalls.get())

            val resolved =
                loadInstalledAppsForPackages(
                    context,
                    listOf("com.alpha.app", "com.missing.app", "com.blank.app", "com.alpha.app"),
                )

            assertEquals(
                listOf(
                    InstalledAppItem(packageName = "com.alpha.app", label = "Alpha App", isSystemApp = false),
                    InstalledAppItem(packageName = "com.blank.app", label = "com.blank.app", isSystemApp = false),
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
    fun `loadInstalledApps intercepts API 33 getInstalledApplications once and excludes self`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            installFakeApp(context, "com.alpha.app", "Alpha App")
            installFakeApp(context, "com.beta.app", "Beta App")
            TrackingPackageManagerShadow.reset()

            val apps = loadInstalledApps(context)

            assertEquals(1, TrackingPackageManagerShadow.installedApplicationsCalls.get())
            assertTrue(apps.any { it.packageName == "com.alpha.app" && it.label == "Alpha App" })
            assertTrue(apps.any { it.packageName == "com.beta.app" && it.label == "Beta App" })
            assertTrue(apps.none { it.packageName == context.packageName })
        }

    @Test
    fun `SplitTunnelEditorSection resolves selected packages without getInstalledApplications and updates when selectedApps changes`() {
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
            listOf("com.a.first", "com.b.second", "com.c.third", "com.d.fourth", "com.e.fifth"),
            TrackingPackageManagerShadow.applicationInfoRequests.toList(),
        )
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.split_tunnel_apps_count, 5, 5))
            .assertIsDisplayed()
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
            listOf("com.0.zero", "com.a.first", "com.b.second", "com.c.third", "com.d.fourth", "com.e.fifth"),
            TrackingPackageManagerShadow.applicationInfoRequests.toList(),
        )
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.split_tunnel_apps_count, 6, 6))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Zero App").assertIsDisplayed()
        composeRule.onNodeWithText("First App").assertIsDisplayed()
        composeRule.onNodeWithText("Second App").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_more_apps, 3)).assertIsDisplayed()
    }

    @Test
    fun `SplitTunnelEditorSection displays VPN-off banner only when vpnEnabled is false`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var vpnEnabled by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override = SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = setOf("com.alpha.app")),
                                vpnEnabled = vpnEnabled,
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bannerText = context.getString(R.string.split_tunnel_vpn_off_banner)
        composeRule.onNodeWithText(bannerText).assertIsDisplayed()

        vpnEnabled = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText(bannerText).assertDoesNotExist()
    }

    @Test
    fun `SplitTunnelEditorSection counts only installed selected apps matching SplitTunnelPicker`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installFakeApp(context, "com.alpha.app", "Alpha App")
        installFakeApp(context, "com.beta.app", "Beta App")

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override =
                                    SplitTunnelOverride(
                                        mode = SplitTunnelMode.Exclude,
                                        apps = setOf("com.alpha.app", "com.beta.app", "com.uninstalled.legacy"),
                                    ),
                            ),
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText(context.resources.getQuantityString(R.plurals.split_tunnel_apps_count, 2, 2))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.split_tunnel_apps_count, 2, 2))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.split_tunnel_apps_count, 3, 3))
            .assertDoesNotExist()
    }

    @Test
    fun `SplitTunnelEditorSection renders leading RadioButtons without dividers between mode rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SplitTunnelEditorSection(
                        state =
                            EditorSplitTunnelState(
                                override = SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = emptySet()),
                                globalMode = SplitTunnelMode.Exclude,
                                globalApps = setOf("com.global.app"),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val modeRows =
            listOf(
                "split_tunnel_mode_radio_global" to context.getString(R.string.split_tunnel_mode_global),
                "split_tunnel_mode_radio_off" to context.getString(R.string.split_tunnel_mode_off),
                "split_tunnel_mode_radio_exclude" to context.getString(R.string.split_tunnel_mode_exclude),
                "split_tunnel_mode_radio_include" to context.getString(R.string.split_tunnel_mode_include),
            )

        for ((radioTag, label) in modeRows) {
            val radioBounds = composeRule.onNodeWithTag(radioTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val titleBounds = composeRule.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(
                "Expected RadioButton ($radioTag) to be leading (left of '$label')",
                radioBounds.right <= titleBounds.left,
            )
        }

        val rowBounds = modeRows.map { (_, label) -> composeRule.onNodeWithText(label).getUnclippedBoundsInRoot() }
        for (i in 0 until rowBounds.lastIndex) {
            val gapDp = abs((rowBounds[i + 1].top - rowBounds[i].bottom).value)
            assertTrue(
                "Expected no HorizontalDivider between mode rows $i and ${i + 1}, but found gap ${gapDp}dp",
                gapDp < 0.5f,
            )
        }
    }

    @Test
    fun `SplitTunnelPicker wired to EditorViewModel restores cleared apps and session cache on Undo`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialApps = setOf("com.alpha.bank", "com.beta.chat")
        val persisted =
            SavedNetwork(
                id = "picker-undo-net",
                config = NetworkConfig(instanceId = "picker-undo-net", networkName = "Picker Net"),
                splitTunnelOverride = SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = initialApps),
            )
        val vm =
            EditorViewModel(
                container = null,
                loadNetwork = { id -> if (id == persisted.id) persisted else null },
            )
        vm.load(persisted.id)
        val sampleApps =
            listOf(
                InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
                InstalledAppItem("com.beta.chat", "Beta Chat", isSystemApp = false),
            )

        var overrideState by mutableStateOf(persisted.splitTunnelOverride)
        composeRule.setContent {
            EasyTierTheme {
                SplitTunnelPicker(
                    title = context.getString(R.string.settings_split_tunnel),
                    mode = overrideState?.mode,
                    selectedApps = overrideState?.apps.orEmpty(),
                    allowUseGlobalDefault = true,
                    globalDefaultSummary =
                        context.resources.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 1, 1),
                    vpnEnabled = true,
                    onSelectMode = {
                        vm.selectSplitTunnelMode(it)
                        overrideState = vm.network.value?.splitTunnelOverride
                    },
                    onToggleApp = {
                        vm.toggleSplitTunnelApp(it)
                        overrideState = vm.network.value?.splitTunnelOverride
                    },
                    onClearApps = {
                        vm.clearSplitTunnelApps()
                        overrideState = vm.network.value?.splitTunnelOverride
                    },
                    onRestoreApps = {
                        vm.restoreSplitTunnelApps(it)
                        overrideState = vm.network.value?.splitTunnelOverride
                    },
                    onBack = {},
                    installedAppsLoader = { sampleApps },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { vm.network.value != null }
        composeRule.waitForIdle()

        // Tap Clear -> both override and cache are cleared
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            emptySet<String>(),
            vm.network.value
                ?.splitTunnelOverride
                ?.apps,
        )

        // Tap Undo -> restores both override and cache
        composeRule.onNodeWithText(context.getString(R.string.common_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            initialApps,
            vm.network.value
                ?.splitTunnelOverride
                ?.apps,
        )

        // Switching Off and back to Exclude restores from the restored cache
        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_mode_off)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            SplitTunnelMode.Off,
            vm.network.value
                ?.splitTunnelOverride
                ?.mode,
        )

        composeRule.onNodeWithText(context.getString(R.string.split_tunnel_mode_exclude)).performClick()
        composeRule.waitForIdle()
        assertEquals(SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = initialApps), vm.network.value?.splitTunnelOverride)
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
                    globalDefaultSummary =
                        context.resources.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 1, 1),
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

        @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
        fun getApplicationInfo(
            packageName: String,
            flags: PackageManager.ApplicationInfoFlags,
        ): ApplicationInfo {
            applicationInfoRequests += packageName
            return super.getApplicationInfo(packageName, flags.value.toInt())
        }

        @Implementation
        override fun getInstalledApplications(flags: Int): MutableList<ApplicationInfo> {
            installedApplicationsCalls.incrementAndGet()
            return super.getInstalledApplications(flags)
        }

        @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
        fun getInstalledApplications(flags: PackageManager.ApplicationInfoFlags): MutableList<ApplicationInfo> {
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
