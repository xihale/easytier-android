package com.easytier.android

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class MainNavigationShellTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: EasyTierApp
        get() = ApplicationProvider.getApplicationContext()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `isSubPageRoute classifies shell, top-level tabs, and subpages accurately`() {
        assertFalse(isSubPageRoute(null))
        assertFalse(isSubPageRoute(TOP_LEVEL_SHELL_ROUTE))
        assertFalse(isSubPageRoute("networks"))
        assertFalse(isSubPageRoute("status"))
        assertFalse(isSubPageRoute("settings"))

        assertTrue(isSubPageRoute("editor/{networkId}"))
        assertTrue(isSubPageRoute("editor/{networkId}?tab={tab}&focus={focus}"))
        assertTrue(isSubPageRoute("editor/new"))
        assertTrue(isSubPageRoute("toml_io?mode={mode}&networkId={networkId}&locked={locked}"))
        assertTrue(isSubPageRoute("settings/dns"))
        assertTrue(isSubPageRoute("settings/split_tunnel"))
        assertTrue(isSubPageRoute("settings/logs"))
    }

    @Test
    fun `isLiveTelemetryActive enables live telemetry only on shell networks and status tabs`() {
        assertTrue(isLiveTelemetryActive(TOP_LEVEL_SHELL_ROUTE, "networks"))
        assertTrue(isLiveTelemetryActive(TOP_LEVEL_SHELL_ROUTE, "status"))

        assertFalse(isLiveTelemetryActive(TOP_LEVEL_SHELL_ROUTE, "settings"))
        assertFalse(isLiveTelemetryActive(TOP_LEVEL_SHELL_ROUTE, null))
        assertFalse(isLiveTelemetryActive("settings/logs", "status"))
        assertFalse(isLiveTelemetryActive("editor/{networkId}", "networks"))
        assertFalse(isLiveTelemetryActive("editor/{networkId}?tab={tab}&focus={focus}", "networks"))
        assertFalse(isLiveTelemetryActive("toml_io?mode={mode}&networkId={networkId}&locked={locked}", "networks"))
        assertFalse(isLiveTelemetryActive(null, "networks"))
    }

    @Test
    fun `top-level tab shell keeps NavigationBar static and preserves active tab and telemetry across subpages`() {
        val container = app.container
        val exportDraftHolder = ExportDraftHolderViewModel()
        val telemetryUpdates = mutableListOf<Boolean>()
        lateinit var rootNavController: NavHostController
        lateinit var tabsNavController: NavHostController

        composeRule.setContent {
            rootNavController = rememberNavController()
            tabsNavController = rememberNavController()
            EasyTierTheme {
                EasyTierAppNavHost(
                    container = container,
                    exportDraftHolder = exportDraftHolder,
                    rootNavController = rootNavController,
                    tabsNavController = tabsNavController,
                    onLiveTelemetryActiveChanged = { telemetryUpdates.add(it) },
                )
            }
        }

        composeRule.waitForIdle()

        val networksLabel = context.getString(R.string.nav_networks)
        val statusLabel = context.getString(R.string.nav_status)
        val settingsLabel = context.getString(R.string.nav_settings)
        val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val settingsTab = tabRole and hasText(settingsLabel)
        val statusTab = tabRole and hasText(statusLabel)
        val networksTab = tabRole and hasText(networksLabel)

        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("networks", tabsNavController.currentDestination?.route)
        assertTrue("Expected live telemetry active on networks tab", telemetryUpdates.last())

        val initialSettingsTabBounds = composeRule.onNode(settingsTab).getBoundsInRoot()

        // Switch to Settings tab
        composeRule.onNode(settingsTab).performClick()
        composeRule.waitForIdle()
        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("settings", tabsNavController.currentDestination?.route)
        assertFalse("Expected live telemetry inactive on settings tab", telemetryUpdates.last())
        assertEquals(
            initialSettingsTabBounds,
            composeRule.onNode(settingsTab).getBoundsInRoot(),
        )

        // Open a settings subpage on the root NavHost and verify NavigationBar never changes height mid-transition
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            rootNavController.navigate("settings/dns")
        }
        composeRule.mainClock.advanceTimeBy(64L)
        composeRule.waitForIdle()
        val midTransitionTabNodes = composeRule.onAllNodes(settingsTab).fetchSemanticsNodes()
        if (midTransitionTabNodes.isNotEmpty()) {
            val bounds = composeRule.onNode(settingsTab).getBoundsInRoot()
            assertEquals(initialSettingsTabBounds.top, bounds.top)
            assertEquals(initialSettingsTabBounds.bottom, bounds.bottom)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals("settings/dns", rootNavController.currentDestination?.route)
        assertFalse("Expected live telemetry inactive on subpage", telemetryUpdates.last())
        composeRule.onAllNodes(networksTab).assertCountEquals(0)

        // Pop back to top-level shell: active tab remains "settings" and NavigationBar returns at exact bounds
        composeRule.runOnIdle {
            rootNavController.popBackStack()
        }
        composeRule.waitForIdle()
        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("settings", tabsNavController.currentDestination?.route)
        assertFalse("Expected live telemetry still inactive on settings tab", telemetryUpdates.last())
        composeRule.onNode(settingsTab).assertIsDisplayed()
        assertEquals(
            initialSettingsTabBounds,
            composeRule.onNode(settingsTab).getBoundsInRoot(),
        )

        // Switch to Status tab, open Logs subpage, and return
        composeRule.onNode(statusTab).performClick()
        composeRule.waitForIdle()
        assertEquals("status", tabsNavController.currentDestination?.route)
        assertTrue("Expected live telemetry active on status tab", telemetryUpdates.last())

        composeRule.runOnIdle {
            rootNavController.navigate("settings/logs")
        }
        composeRule.waitForIdle()
        assertEquals("settings/logs", rootNavController.currentDestination?.route)
        assertFalse("Expected live telemetry inactive on logs subpage", telemetryUpdates.last())

        composeRule.runOnIdle {
            rootNavController.popBackStack()
        }
        composeRule.waitForIdle()
        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("status", tabsNavController.currentDestination?.route)
        assertTrue("Expected live telemetry restored on status tab", telemetryUpdates.last())
    }

    @Test
    fun `external import payloads route accurately from both top-level tabs and subpages`() {
        val container = app.container
        val exportDraftHolder = ExportDraftHolderViewModel()
        lateinit var rootNavController: NavHostController
        lateinit var tabsNavController: NavHostController

        composeRule.setContent {
            rootNavController = rememberNavController()
            tabsNavController = rememberNavController()
            EasyTierTheme {
                EasyTierAppNavHost(
                    container = container,
                    exportDraftHolder = exportDraftHolder,
                    rootNavController = rootNavController,
                    tabsNavController = tabsNavController,
                )
            }
        }

        composeRule.waitForIdle()

        // Move to Settings tab, then open a subpage
        composeRule.onNodeWithText(context.getString(R.string.nav_settings)).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            rootNavController.navigate("settings/dns")
        }
        composeRule.waitForIdle()
        assertEquals("settings/dns", rootNavController.currentDestination?.route)

        // Enqueue UrlPayload while on a subpage: should return to top-level shell on "networks"
        composeRule.runOnIdle {
            exportDraftHolder.enqueueExternalImport(
                ExternalImportPayload.UrlPayload("https://example.com/mesh.toml"),
            )
        }
        composeRule.waitForIdle()
        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("networks", tabsNavController.currentDestination?.route)

        // Enqueue UriPayload from top-level tab: should open toml_io on root NavHost
        composeRule.runOnIdle {
            exportDraftHolder.enqueueExternalImport(
                ExternalImportPayload.UriPayload(Uri.parse("content://com.example.files/mesh.toml")),
            )
        }
        composeRule.waitForIdle()
        assertTrue(
            rootNavController.currentDestination?.route?.startsWith("toml_io") == true,
        )

        // Enqueue TextPayload while already on toml_io: should stay on toml_io without duplicating entries
        val backStackCountBeforeText = rootNavController.currentBackStack.value.size
        composeRule.runOnIdle {
            exportDraftHolder.enqueueExternalImport(
                ExternalImportPayload.TextPayload("network_name = \"demo\""),
            )
        }
        composeRule.waitForIdle()
        assertTrue(
            rootNavController.currentDestination?.route?.startsWith("toml_io") == true,
        )
        assertEquals(backStackCountBeforeText, rootNavController.currentBackStack.value.size)
    }

    @Test
    fun `networks screen BackHandler dismisses search before exiting app`() {
        val container = app.container
        runBlocking {
            val saved =
                NetworksRepository.newNetwork(
                    NetworkConfig(
                        networkName = "alpha-mesh",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    ),
                )
            container.networksRepository.save(saved)
        }

        val exportDraftHolder = ExportDraftHolderViewModel()
        lateinit var rootNavController: NavHostController
        lateinit var tabsNavController: NavHostController
        var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null

        composeRule.setContent {
            rootNavController = rememberNavController()
            tabsNavController = rememberNavController()
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            EasyTierTheme {
                EasyTierAppNavHost(
                    container = container,
                    exportDraftHolder = exportDraftHolder,
                    rootNavController = rootNavController,
                    tabsNavController = tabsNavController,
                )
            }
        }

        composeRule.waitForIdle()

        val searchPlaceholder = context.getString(R.string.networks_search_placeholder)
        val searchIconDescription = context.getString(R.string.common_search)

        // Activate search on NetworksScreen
        composeRule.onNodeWithContentDescription(searchIconDescription).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(searchPlaceholder).assertIsDisplayed()

        // Press Back: search should close while staying on networks tab in top-level shell
        composeRule.runOnIdle {
            backDispatcher!!.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(searchPlaceholder).assertCountEquals(0)
        assertEquals(TOP_LEVEL_SHELL_ROUTE, rootNavController.currentDestination?.route)
        assertEquals("networks", tabsNavController.currentDestination?.route)
    }

    @Test
    fun `dns settings Magic DNS banner deep-links editor to AdvancedTab with MagicDnsControl visible`() {
        val container = app.container
        val saved =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "magic-dns-target",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        enableMagicDns = false,
                    ),
                ).copy(enabled = true)
        runBlocking {
            container.networksRepository.getAll().forEach { container.networksRepository.delete(it.id) }
            container.networksRepository.save(saved)
        }

        try {
            val exportDraftHolder = ExportDraftHolderViewModel()
            lateinit var rootNavController: NavHostController
            lateinit var tabsNavController: NavHostController

            composeRule.setContent {
                rootNavController = rememberNavController()
                tabsNavController = rememberNavController()
                EasyTierTheme {
                    EasyTierAppNavHost(
                        container = container,
                        exportDraftHolder = exportDraftHolder,
                        rootNavController = rootNavController,
                        tabsNavController = tabsNavController,
                    )
                }
            }

            composeRule.waitForIdle()
            composeRule.runOnIdle {
                rootNavController.navigate("settings/dns")
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeRule
                    .onAllNodesWithText(context.getString(R.string.dns_magic_status_action_enable))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            composeRule
                .onNodeWithText(context.getString(R.string.dns_magic_status_action_enable))
                .performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeRule
                    .onAllNodesWithText(context.getString(R.string.flag_magic_dns))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            assertEquals(
                "editor/{networkId}?tab={tab}&focus={focus}",
                rootNavController.currentDestination?.route,
            )
            assertEquals(1, rootNavController.currentBackStackEntry?.arguments?.getInt("tab"))
            assertEquals("magic_dns", rootNavController.currentBackStackEntry?.arguments?.getString("focus"))
            composeRule.onNodeWithText(context.getString(R.string.flag_magic_dns)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.flag_magic_dns_subtitle)).assertIsDisplayed()
        } finally {
            runBlocking {
                container.networksRepository.delete(saved.id)
            }
        }
    }
}
