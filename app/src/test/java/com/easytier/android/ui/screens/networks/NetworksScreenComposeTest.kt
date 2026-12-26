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
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.screens.status.ExitNodeEffectiveStatus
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
    fun `loading state shows placeholder without empty state or FAB and transitions to saved list`() {
        var networksState by mutableStateOf<NetworksListState>(NetworksListState.Loading)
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
                    networksState = networksState,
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
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }

        // Loading state renders calm placeholders and never shows EmptyState, Hero switch, or FAB
        composeRule.onNodeWithTag("networks_loading_hero").assertIsDisplayed()
        composeRule.onAllNodesWithTag("networks_loading_row").assertCountEquals(2)
        composeRule.onAllNodesWithText(context.getString(R.string.networks_empty_title)).assertCountEquals(0)
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_add_sheet_title))
            .assertCountEquals(0)

        // Transition directly from Loading to Loaded(saved) without ever showing EmptyState
        networksState = NetworksListState.Loaded(listOf(saved))
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag("networks_loading_hero").assertCountEquals(0)
        composeRule.onAllNodesWithText(context.getString(R.string.networks_empty_title)).assertCountEquals(0)
        composeRule.onNodeWithText("office-mesh").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title)).assertIsDisplayed()
    }

    @Test
    fun `empty state hides hero switch and duplicate FAB while opening AddNetworkSheet with four canonical actions`() {
        var networksState by mutableStateOf<NetworksListState>(NetworksListState.Loading)
        var showSheet by mutableStateOf(false)
        val snackbar = SnackbarHostState()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = networksState,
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
                    onOpenAddSheet = { showSheet = true },
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
                if (showSheet) {
                    AddNetworkSheet(
                        onDismiss = { showSheet = false },
                        onScanQr = {},
                        onImportFile = {},
                        onCreateManual = {},
                        onPasteToml = {},
                    )
                }
            }
        }

        // Transitions from Loading to Empty
        networksState = NetworksListState.Loaded(emptyList())
        composeRule.waitForIdle()

        // Zero service switches when empty
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        // Header Import IconButton removed
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.common_import))
            .assertCountEquals(0)
        // Duplicate FAB is hidden on empty list
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_add_sheet_title))
            .assertCountEquals(0)

        val emptyHint = context.getString(R.string.networks_empty_hint)
        assertFalse(emptyHint.contains("bottom right", ignoreCase = true))
        composeRule.onNodeWithText(emptyHint).assertIsDisplayed()

        // Single primary Add network button opens AddNetworkSheet
        val addButton = composeRule.onNodeWithText(context.getString(R.string.networks_add_sheet_title))
        addButton.assertIsDisplayed()
        addButton.performClick()
        composeRule.waitForIdle()

        val scanQrBounds =
            composeRule
                .onNodeWithText(
                    context.getString(R.string.networks_add_scan_qr),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val importFileBounds =
            composeRule
                .onNodeWithText(
                    context.getString(R.string.networks_add_import_file),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val createManualBounds =
            composeRule
                .onNodeWithText(
                    context.getString(R.string.networks_add_create_manual),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val pasteTomlBounds =
            composeRule
                .onNodeWithText(
                    context.getString(R.string.networks_add_paste_toml),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        assertTrue(scanQrBounds.top < importFileBounds.top)
        assertTrue(importFileBounds.top < createManualBounds.top)
        assertTrue(createManualBounds.top < pasteTomlBounds.top)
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
                    networksState = NetworksListState.Loaded(listOf(saved)),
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
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = { showSheet = true },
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
    fun `prefilled TomlIoScreen shows dismissible review banner for ParseError, Warnings, and DuplicateName`() {
        val cases =
            listOf(
                DirectImportReviewReason.ParseError to R.string.toml_review_banner_parse_error,
                DirectImportReviewReason.Warnings to R.string.toml_review_banner_warnings,
                DirectImportReviewReason.DuplicateName to R.string.toml_review_banner_duplicate_name,
            )
        var activeReason by mutableStateOf<DirectImportReviewReason?>(DirectImportReviewReason.ParseError)

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    initialMode = TomlIoMode.Import,
                    initialImportText = "[network_identity]\nnetwork_name = \"office-mesh\"",
                    initialReviewReason = activeReason,
                    lockMode = true,
                    onBack = {},
                    onImported = {},
                )
            }
        }

        for ((reason, expectedRes) in cases) {
            activeReason = reason
            composeRule.waitForIdle()
            val expectedMessage = context.getString(expectedRes)
            composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()

            // Dismissing hides the review banner
            composeRule
                .onNodeWithContentDescription(context.getString(R.string.common_close))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText(expectedMessage).assertCountEquals(0)
        }
    }

    @Test
    fun `network row overflow button has 48dp touch target, exposes Edit and Delete menu items, and preserves accessibility actions`() {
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

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = { editedIds += it },
                    onRequestDelete = { deletedNetworks += it },
                )
            }
        }

        val overflowButton =
            composeRule.onNodeWithContentDescription(
                context.getString(R.string.networks_row_more_actions, "office-mesh"),
            )
        overflowButton
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Open menu and trigger Edit
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_edit)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id), editedIds)

        // Open menu and trigger Delete
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_delete)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved), deletedNetworks)

        // Row tap still invokes Edit
        composeRule.onNodeWithText("office-mesh").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id, saved.id), editedIds)

        // Accessibility custom actions ("Edit network" and "Delete network") are preserved
        val customActions =
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test.SemanticsMatcher("has custom actions") { node ->
                        SemanticsActions.CustomActions in node.config
                    },
                ).fetchSemanticsNodes()
                .flatMap { it.config[SemanticsActions.CustomActions] }
                .map { it.label }
        assertTrue(context.getString(R.string.networks_a11y_edit) in customActions)
        assertTrue(context.getString(R.string.networks_a11y_delete) in customActions)
    }

    @Test
    fun `swiping network row right does not trigger edit or haptic`() {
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
                        networksState = NetworksListState.Loaded(listOf(saved)),
                        rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                        snackbar = snackbar,
                        heroContent = {},
                        onOpenAddSheet = {},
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

        assertTrue(editedIds.isEmpty())
        assertTrue(deletedNetworks.isEmpty())
        assertTrue(hapticsRecorded.isEmpty())
        rowNode.assertIsDisplayed()
        assertEquals(initialBounds, rowNode.getBoundsInRoot())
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
                        networksState = NetworksListState.Loaded(listOf(saved)),
                        rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                        snackbar = snackbar,
                        heroContent = {},
                        onOpenAddSheet = {},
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

    @Test
    fun `NetworksViewModel starts in Loading and NetworksScreen overflow menu Delete opens confirmation dialog`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val vm = NetworksViewModel(app.container)
        assertEquals(NetworksListState.Loading, vm.networksState.value)

        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "delete-me-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        runBlocking { app.container.networksRepository.save(saved) }

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreen(
                    container = app.container,
                    onCreateNetwork = {},
                    onEditNetwork = {},
                    onOpenStatus = {},
                )
            }
        }

        val overflowDesc = context.getString(R.string.networks_row_more_actions, "delete-me-mesh")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithContentDescription(overflowDesc).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithContentDescription(overflowDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_delete)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.networks_delete_title)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_delete_message, "delete-me-mesh"))
            .assertIsDisplayed()
    }

    @Test
    fun `active exit node banner renders below ServiceHeroCard with pills and one-tap Disable button`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    exitNodes = listOf("10.144.144.1"),
                ),
            )
        var activeExitNodes by mutableStateOf(
            listOf(
                ActiveExitNodeBanner(
                    savedNetworkId = saved.id,
                    networkName = "office-mesh",
                    peerHostname = "tokyo-gw-01",
                    peerIp = "10.144.144.1",
                    status = ExitNodeEffectiveStatus.ACTIVE,
                ),
            ),
        )
        val disabledCalls = mutableListOf<Pair<String?, String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Running("10.144.144.12")),
                    snackbar = snackbar,
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Running,
                            statusText = context.getString(R.string.networks_hero_running, 1, 1),
                            headline = "10.144.144.12",
                            stats = listOf("4 nodes", "18.4 MB", "142.6 MB"),
                            onToggle = {},
                            onClick = {},
                        )
                    },
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    activeExitNodes = activeExitNodes,
                    allowLanAccess = true,
                    onDisableExitNode = { id, name ->
                        disabledCalls.add(id to name)
                        activeExitNodes = emptyList()
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val heroBounds = composeRule.onNodeWithText("10.144.144.12").getBoundsInRoot()
        val bannerNode = composeRule.onNodeWithTag("networks_active_exit_node_banner").assertIsDisplayed()
        val bannerBounds = bannerNode.getBoundsInRoot()
        val sectionHeaderBounds =
            composeRule.onNodeWithText(context.getString(R.string.networks_mine)).getBoundsInRoot()

        assertTrue("Banner should sit below ServiceHeroCard", heroBounds.bottom <= bannerBounds.top)
        assertTrue("Banner should sit above My networks header", bannerBounds.bottom <= sectionHeaderBounds.top)

        composeRule.onNodeWithText(context.getString(R.string.status_exit_node)).assertIsDisplayed()
        composeRule.onNodeWithText("tokyo-gw-01").assertIsDisplayed()
        composeRule.onNodeWithText("10.144.144.1").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_lan_allowed_badge)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_status_active)).assertIsDisplayed()

        // Tap Disable -> invokes callback and removes banner when list clears
        composeRule
            .onNodeWithText(context.getString(R.string.status_exit_node_action_disable))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(saved.id to "office-mesh"), disabledCalls)
        composeRule.onAllNodesWithTag("networks_active_exit_node_banner").assertCountEquals(0)
    }
}
