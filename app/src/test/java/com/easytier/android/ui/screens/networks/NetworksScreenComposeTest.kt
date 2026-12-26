package com.easytier.android.ui.screens.networks

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.screens.toml.TomlIoMode
import com.easytier.android.ui.screens.toml.TomlIoScreen
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class NetworksScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `empty state hides hero switch and header import icon while exposing FAB, scan QR, create, and import actions`() {
        var addSheetClicks = 0
        var scanQrClicks = 0
        var createClicks = 0
        var importClicks = 0
        val snackbar = SnackbarHostState()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networks = emptyList(),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Stopped,
                            statusText = context.getString(R.string.networks_hero_not_running_no_selection),
                            headline = null,
                            stats = emptyList(),
                            onToggle = {},
                            onClick = {},
                        )
                    },
                    onOpenAddSheet = { addSheetClicks++ },
                    onScanQr = { scanQrClicks++ },
                    onCreateNetwork = { createClicks++ },
                    onImportToml = { importClicks++ },
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }

        // Zero service switches when empty
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        // Header Import IconButton removed
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.common_import))
            .assertCountEquals(0)
        // FAB is visible on empty list and opens AddNetworkSheet
        val fab = composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title))
        fab.assertIsDisplayed()

        // Empty state offers New network, Scan QR code, and Import TOML config
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_new))
            .assertCountEquals(1)
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_add_scan_qr))
            .assertCountEquals(1)
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_import_toml))
            .assertCountEquals(1)

        val emptyHint = context.getString(R.string.networks_empty_hint)
        assertFalse(emptyHint.contains("bottom right", ignoreCase = true))
        composeRule.onNodeWithText(emptyHint).assertIsDisplayed()

        fab.performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_new)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_scan_qr)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_import_toml)).performClick()
        assertEquals(1, addSheetClicks)
        assertEquals(1, createClicks)
        assertEquals(1, scanQrClicks)
        assertEquals(1, importClicks)
    }

    @Test
    fun `populated screen hides header upload icon and positions snackbar above FAB without overlap`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "default",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networks = listOf(saved),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                    snackbar = snackbar,
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Stopped,
                            statusText = context.getString(R.string.networks_hero_not_running, 1),
                            headline = null,
                            stats = emptyList(),
                            onToggle = {},
                            onClick = {},
                        )
                    },
                    onOpenAddSheet = {},
                    onScanQr = {},
                    onCreateNetwork = {},
                    onImportToml = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }

        // Unlabeled 20dp header import icon is removed on populated list
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.common_import))
            .assertCountEquals(0)
        val fabNode = composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title))
        fabNode.assertIsDisplayed()

        composeRule.runOnIdle {
            // Trigger snackbar without blocking main thread
        }
        val snackbarThread =
            Thread {
                runBlocking {
                    snackbar.showSnackbar("Service error message")
                }
            }
        snackbarThread.start()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Service error message").fetchSemanticsNodes().isNotEmpty()
        }

        val snackbarBounds = composeRule.onNodeWithText("Service error message").getBoundsInRoot()
        val fabBounds = fabNode.getBoundsInRoot()
        assertTrue(
            "Expected snackbar bottom (${snackbarBounds.bottom}) <= FAB top (${fabBounds.top})",
            snackbarBounds.bottom <= fabBounds.top,
        )

        snackbar.currentSnackbarData?.dismiss()
        snackbarThread.join(2_000)
    }

    @Test
    fun `tapping FAB opens AddNetworkSheet with four labeled actions and dispatches callbacks`() {
        var showSheet by mutableStateOf(false)
        var scanQrClicks = 0
        var importFileClicks = 0
        var createManualClicks = 0
        var pasteTomlClicks = 0
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networks = listOf(saved),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = { showSheet = true },
                    onScanQr = {},
                    onCreateNetwork = {},
                    onImportToml = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
                if (showSheet) {
                    AddNetworkSheet(
                        onDismiss = { showSheet = false },
                        onScanQr = { scanQrClicks++ },
                        onImportFile = { importFileClicks++ },
                        onCreateManual = { createManualClicks++ },
                        onPasteToml = { pasteTomlClicks++ },
                    )
                }
            }
        }

        val fab = composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title))
        fab.performClick()
        composeRule.waitForIdle()

        // Verify title, all four actions, and touch target heights
        composeRule.onNodeWithText(context.getString(R.string.networks_add_sheet_title)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_scan_qr))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_import_file))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_create_manual))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_paste_toml))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Dispatch each action via semantics action (ModalBottomSheet renders in a separate Dialog window)
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_scan_qr))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, scanQrClicks)
        assertFalse(showSheet)

        fab.performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_import_file))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, importFileClicks)

        fab.performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_create_manual))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, createManualClicks)

        fab.performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_paste_toml))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, pasteTomlClicks)
    }

    @Test
    fun `AddNetworkSheetContent dispatches all four pointer clicks`() {
        var scanQrClicks = 0
        var importFileClicks = 0
        var createManualClicks = 0
        var pasteTomlClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                AddNetworkSheetContent(
                    onScanQr = { scanQrClicks++ },
                    onImportFile = { importFileClicks++ },
                    onCreateManual = { createManualClicks++ },
                    onPasteToml = { pasteTomlClicks++ },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.networks_add_scan_qr)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_import_file)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_create_manual)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_paste_toml)).performClick()

        assertEquals(1, scanQrClicks)
        assertEquals(1, importFileClicks)
        assertEquals(1, createManualClicks)
        assertEquals(1, pasteTomlClicks)
    }

    @Test
    fun `prefilled TomlIoScreen shows duplicate validation banner on duplicate fallback`() {
        val existing =
            NetworksRepository.newNetwork(
                NetworkConfig(networkName = "office-mesh"),
            )
        val duplicateToml =
            """
            [network_identity]
            network_name = "office-mesh"
            network_secret = "secret"
            """.trimIndent()

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(existing),
                    initialMode = TomlIoMode.Import,
                    initialImportText = duplicateToml,
                    lockMode = true,
                    onBack = {},
                    onImported = {},
                )
            }
        }

        val expectedError = context.getString(R.string.toml_duplicate_banner, "office-mesh")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    @Test
    fun `prefilled TomlIoScreen shows warning validation banner on warning fallback`() {
        val warningToml =
            """
            [network_identity]
            network_name = "branch-mesh"
            network_secret = "secret"

            [[proxy_network]]
            cidr = ""
            """.trimIndent()

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    initialMode = TomlIoMode.Import,
                    initialImportText = warningToml,
                    lockMode = true,
                    onBack = {},
                    onImported = {},
                )
            }
        }

        val expectedDetected = context.getString(R.string.toml_detected_network, "branch-mesh")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(expectedDetected).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedDetected).assertIsDisplayed()
        composeRule
            .onNodeWithText("proxy_network[1]", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun `swiping network row right invokes onEditNetwork, fires haptic once, and resets to settled`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        val editedIds = mutableListOf<String>()
        val deletedNetworks = mutableListOf<SavedNetwork>()
        val hapticsRecorded = mutableListOf<Int>()
        val recordingView =
            object : View(context) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    hapticsRecorded += feedbackConstant
                    return true
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalView provides recordingView) {
                    NetworksScreenContent(
                        networks = listOf(saved),
                        rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                        snackbar = snackbar,
                        heroContent = {},
                        onOpenAddSheet = {},
                        onScanQr = {},
                        onCreateNetwork = {},
                        onImportToml = {},
                        onToggleEnabled = { _, _ -> },
                        onEditNetwork = { editedIds += it },
                        onRequestDelete = { deletedNetworks += it },
                    )
                }
            }
        }

        val rowNode = composeRule.onNodeWithText("office-mesh")
        val initialBounds = rowNode.getBoundsInRoot()

        rowNode.performTouchInput { swipeRight() }
        composeRule.waitForIdle()

        assertEquals(listOf(saved.id), editedIds)
        assertTrue(deletedNetworks.isEmpty())
        assertEquals(
            listOf(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE),
            hapticsRecorded,
        )

        rowNode.assertIsDisplayed()
        assertEquals(initialBounds, rowNode.getBoundsInRoot())
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_a11y_swipe_edit))
            .assertCountEquals(0)
    }

    @Test
    fun `swiping network row left invokes onRequestDelete, fires haptic once, and resets to settled`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "home-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        val editedIds = mutableListOf<String>()
        val deletedNetworks = mutableListOf<SavedNetwork>()
        val hapticsRecorded = mutableListOf<Int>()
        val recordingView =
            object : View(context) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    hapticsRecorded += feedbackConstant
                    return true
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalView provides recordingView) {
                    NetworksScreenContent(
                        networks = listOf(saved),
                        rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                        snackbar = snackbar,
                        heroContent = {},
                        onOpenAddSheet = {},
                        onScanQr = {},
                        onCreateNetwork = {},
                        onImportToml = {},
                        onToggleEnabled = { _, _ -> },
                        onEditNetwork = { editedIds += it },
                        onRequestDelete = { deletedNetworks += it },
                    )
                }
            }
        }

        val rowNode = composeRule.onNodeWithText("home-mesh")
        val initialBounds = rowNode.getBoundsInRoot()

        rowNode.performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(listOf(saved), deletedNetworks)
        assertTrue(editedIds.isEmpty())
        assertEquals(
            listOf(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE),
            hapticsRecorded,
        )

        rowNode.assertIsDisplayed()
        assertEquals(initialBounds, rowNode.getBoundsInRoot())
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_a11y_swipe_delete))
            .assertCountEquals(0)
    }
}
