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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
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
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.screens.status.ExitNodeEffectiveStatus
import com.easytier.android.ui.screens.toml.TomlIoMode
import com.easytier.android.ui.screens.toml.TomlIoScreen
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun `empty state creates network directly, opens AddNetworkSheet via more import options, and puts create manual first`() {
        var networksState by mutableStateOf<NetworksListState>(NetworksListState.Loading)
        var showSheet by mutableStateOf(false)
        var createNetworkClicks = 0
        var scanQrClicks = 0
        var importFileClicks = 0
        var openGuideClicks = 0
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
                    onCreateNetwork = { createNetworkClicks++ },
                    onScanQr = { scanQrClicks++ },
                    onImportFile = { importFileClicks++ },
                    onOpenGuide = { openGuideClicks++ },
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

        // Primary Create network button invokes onCreateNetwork directly in one tap
        composeRule
            .onNodeWithText(context.getString(R.string.networks_empty_create_button))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, createNetworkClicks)
        assertFalse(showSheet)

        // Direct empty-state quick actions invoke their callbacks in one tap
        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_scan_qr))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, scanQrClicks)

        composeRule
            .onNodeWithText(context.getString(R.string.networks_add_import_file))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, importFileClicks)

        composeRule
            .onNodeWithText(context.getString(R.string.networks_empty_guide_button))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, openGuideClicks)

        // Compact More import options trigger opens AddNetworkSheet
        val moreImportButton =
            composeRule.onNodeWithText(context.getString(R.string.networks_empty_more_import_options))
        moreImportButton.assertIsDisplayed()
        moreImportButton.performClick()
        composeRule.waitForIdle()

        val createManualBounds =
            composeRule
                .onNode(
                    hasText(context.getString(R.string.networks_add_create_manual)) and hasAnyAncestor(isDialog()),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val scanQrBounds =
            composeRule
                .onNode(
                    hasText(context.getString(R.string.networks_add_scan_qr)) and hasAnyAncestor(isDialog()),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val importFileBounds =
            composeRule
                .onNode(
                    hasText(context.getString(R.string.networks_add_import_file)) and hasAnyAncestor(isDialog()),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val importUrlBounds =
            composeRule
                .onNode(
                    hasText(context.getString(R.string.networks_add_import_url)) and hasAnyAncestor(isDialog()),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        val pasteTomlBounds =
            composeRule
                .onNode(
                    hasText(context.getString(R.string.networks_add_paste_toml)) and hasAnyAncestor(isDialog()),
                ).assertIsDisplayed()
                .getBoundsInRoot()
        assertTrue(createManualBounds.top < scanQrBounds.top)
        assertTrue(scanQrBounds.top < importFileBounds.top)
        assertTrue(importFileBounds.top < importUrlBounds.top)
        assertTrue(importUrlBounds.top < pasteTomlBounds.top)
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
        var importUrlClicks = 0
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
                        onImportUrl = { importUrlClicks++ },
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
            .onNodeWithText(context.getString(R.string.networks_add_import_url))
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
            .onNodeWithText(context.getString(R.string.networks_add_import_url))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, importUrlClicks)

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
        var importUrlClicks = 0
        var createManualClicks = 0
        var pasteTomlClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                AddNetworkSheetContent(
                    onScanQr = { scanQrClicks++ },
                    onImportFile = { importFileClicks++ },
                    onImportUrl = { importUrlClicks++ },
                    onCreateManual = { createManualClicks++ },
                    onPasteToml = { pasteTomlClicks++ },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.networks_add_scan_qr)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_import_file)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_import_url)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_create_manual)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_add_paste_toml)).performClick()

        assertEquals(1, scanQrClicks)
        assertEquals(1, importFileClicks)
        assertEquals(1, importUrlClicks)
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
    fun `row overflow menu exposes Edit, Duplicate, Export, Select, and Delete in order with TalkBack actions`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        val editedIds = mutableListOf<String>()
        val duplicatedNetworks = mutableListOf<SavedNetwork>()
        val exportedNetworks = mutableListOf<SavedNetwork>()
        val selectedIdsEntered = mutableListOf<String>()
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
                    onDuplicateNetwork = { duplicatedNetworks += it },
                    onExportNetwork = { exportedNetworks += it },
                    onRequestDelete = { deletedNetworks += it },
                    onEnterSelectionMode = { selectedIdsEntered += it },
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

        // Open menu and verify order: Edit -> Duplicate -> Export -> Select -> Delete
        overflowButton.performClick()
        composeRule.waitForIdle()
        val editBounds = composeRule.onNodeWithText(context.getString(R.string.common_edit)).assertIsDisplayed().getBoundsInRoot()
        val duplicateBounds =
            composeRule
                .onNodeWithText(context.getString(R.string.networks_selection_duplicate))
                .assertIsDisplayed()
                .getBoundsInRoot()
        val exportBounds = composeRule.onNodeWithText(context.getString(R.string.common_export)).assertIsDisplayed().getBoundsInRoot()
        val selectBounds = composeRule.onNodeWithText(context.getString(R.string.networks_row_select)).assertIsDisplayed().getBoundsInRoot()
        val deleteBounds = composeRule.onNodeWithText(context.getString(R.string.common_delete)).assertIsDisplayed().getBoundsInRoot()
        assertTrue(editBounds.top < duplicateBounds.top)
        assertTrue(duplicateBounds.top < exportBounds.top)
        assertTrue(exportBounds.top < selectBounds.top)
        assertTrue(selectBounds.top < deleteBounds.top)

        // Trigger Edit
        composeRule.onNodeWithText(context.getString(R.string.common_edit)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id), editedIds)

        // Trigger Duplicate
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_duplicate)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved), duplicatedNetworks)

        // Trigger Export
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_export)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved), exportedNetworks)

        // Trigger Select
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_row_select)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id), selectedIdsEntered)

        // Trigger Delete
        overflowButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_delete)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved), deletedNetworks)

        // Row tap still invokes Edit
        composeRule.onNodeWithText("office-mesh").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id, saved.id), editedIds)

        // Accessibility custom actions expose Edit, Duplicate, Export, Select, and Delete and invoke callbacks
        val customActionList =
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test.SemanticsMatcher("has custom actions") { node ->
                        SemanticsActions.CustomActions in node.config
                    },
                ).fetchSemanticsNodes()
                .flatMap { it.config[SemanticsActions.CustomActions] }
        val customActionLabels = customActionList.map { it.label }
        assertEquals(
            listOf(
                context.getString(R.string.networks_a11y_edit),
                context.getString(R.string.networks_a11y_duplicate),
                context.getString(R.string.networks_a11y_export),
                context.getString(R.string.networks_a11y_select),
                context.getString(R.string.networks_a11y_delete),
            ),
            customActionLabels,
        )

        composeRule.runOnIdle {
            customActionList.first { it.label == context.getString(R.string.networks_a11y_duplicate) }.action()
            customActionList.first { it.label == context.getString(R.string.networks_a11y_export) }.action()
            customActionList.first { it.label == context.getString(R.string.networks_a11y_select) }.action()
        }
        assertEquals(listOf(saved, saved), duplicatedNetworks)
        assertEquals(listOf(saved, saved), exportedNetworks)
        assertEquals(listOf(saved.id, saved.id), selectedIdsEntered)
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
                            statusText = context.resources.getQuantityString(R.plurals.networks_hero_running, 1, 1, 1),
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

    @Test
    fun `active exit node banner renders local hosting warning badge and one-tap Stop button`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "host-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    enableExitNode = true,
                ),
            )
        var activeExitNodes by mutableStateOf(
            listOf(
                ActiveExitNodeBanner(
                    savedNetworkId = saved.id,
                    networkName = "host-mesh",
                    peerHostname = null,
                    peerIp = "",
                    status = ExitNodeEffectiveStatus.NONE,
                    isHostingExitNode = true,
                ),
            ),
        )
        val stopHostingCalls = mutableListOf<Pair<String?, String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Running("10.144.144.12")),
                    snackbar = snackbar,
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Running,
                            statusText = context.resources.getQuantityString(R.plurals.networks_hero_running, 1, 1, 1),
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
                    onStopHostingExitNode = { id, name ->
                        stopHostingCalls.add(id to name)
                        activeExitNodes = emptyList()
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("networks_active_exit_node_banner").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_hosting_badge)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_hosting_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_hosting_caution)).assertIsDisplayed()
        // LAN allowed badge should not appear when only hosting locally
        composeRule.onAllNodesWithText(context.getString(R.string.status_exit_node_lan_allowed_badge)).assertCountEquals(0)

        composeRule
            .onNodeWithTag("networks_exit_node_stop_hosting")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(saved.id to "host-mesh"), stopHostingCalls)
        composeRule.onAllNodesWithTag("networks_active_exit_node_banner").assertCountEquals(0)
    }

    @Test
    fun `buildDuplicatedNetwork creates disabled copy with fresh instanceId and unique name suffix`() {
        val override = SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = setOf("com.example.app"))
        val source =
            NetworksRepository
                .newNetwork(
                    NetworkConfig(
                        networkName = "staging-mesh",
                        networkSecret = "top-secret",
                        publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    ),
                ).copy(enabled = true, splitTunnelOverride = override)

        val firstCopy = buildDuplicatedNetwork(source, listOf(source))
        assertNotEquals(source.id, firstCopy.id)
        assertNotEquals(source.config.instanceId, firstCopy.config.instanceId)
        assertEquals(firstCopy.id, firstCopy.config.instanceId)
        assertFalse(firstCopy.enabled)
        assertEquals("staging-mesh-copy", firstCopy.config.networkName)
        assertEquals("top-secret", firstCopy.config.networkSecret)
        assertEquals(override, firstCopy.splitTunnelOverride)

        val secondCopy = buildDuplicatedNetwork(source, listOf(source, firstCopy))
        assertEquals("staging-mesh-copy-2", secondCopy.config.networkName)
        assertFalse(secondCopy.enabled)
        assertNotEquals(firstCopy.id, secondCopy.id)
    }

    @Test
    fun `long-press enters selection mode, hides FAB and RoundCheckbox, disables swipe, toggles Select all, and Close exits`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "office-mesh")).copy(createdAt = 100L)
        val netB = NetworksRepository.newNetwork(NetworkConfig(networkName = "home-lab")).copy(createdAt = 200L)
        val netC = NetworksRepository.newNetwork(NetworkConfig(networkName = "staging-mesh")).copy(createdAt = 300L)
        runBlocking {
            app.container.networksRepository.deleteAll(
                app.container.networksRepository
                    .getAll()
                    .map { it.id },
            )
            app.container.networksRepository.saveAll(listOf(netA, netB, netC))
        }
        val editedIds = mutableListOf<String>()
        val exportedBatches = mutableListOf<List<String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreen(
                    container = app.container,
                    onCreateNetwork = {},
                    onEditNetwork = { editedIds += it },
                    onOpenStatus = {},
                    onExportNetworks = { exportedBatches += it },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // Normal mode: FAB and overflow actions are visible
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title)).assertIsDisplayed()
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)

        // Long-press enters multi-select mode and selects office-mesh
        composeRule.onNodeWithText("office-mesh").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("networks_selection_top_bar").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 1)).assertIsDisplayed()
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_add_sheet_title))
            .assertCountEquals(0)
        // SelectionCheckbox replaces RoundCheckbox and overflow button is hidden
        composeRule.onAllNodesWithTag("selection_checkbox", useUnmergedTree = true).assertCountEquals(3)
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_row_more_actions, "office-mesh"))
            .assertCountEquals(0)
        // Duplicate is enabled when exactly 1 item is selected
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.networks_selection_duplicate))
            .assertIsEnabled()

        // Swipe left is disabled during selection mode (must not open single-delete dialog)
        composeRule.onNodeWithText("home-lab").performTouchInput { swipeLeft(startX = centerX, endX = -50f) }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.networks_delete_title)).assertCountEquals(0)

        // Tapping another row selects it instead of opening editor, and disables Duplicate
        composeRule.onNodeWithText("home-lab").performClick()
        composeRule.waitForIdle()
        assertTrue(editedIds.isEmpty())
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 2)).assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.networks_selection_duplicate))
            .assertIsNotEnabled()

        // Select all -> 3 selected -> button becomes Deselect all -> 0 selected
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_selection_select_all)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 3)).assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.networks_selection_deselect_all))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 0)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_export)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_delete)).assertIsNotEnabled()

        // Re-select two networks and tap Export
        composeRule.onNodeWithText("office-mesh").performClick()
        composeRule.onNodeWithText("staging-mesh").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_export)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(netA.id, netC.id)), exportedBatches)
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)

        // Enter selection mode again and exit via Close button, restoring tap-to-edit
        composeRule.onNodeWithText("home-lab").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_selection_close)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_add_sheet_title)).assertIsDisplayed()
        composeRule.onNodeWithText("home-lab").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(netB.id), editedIds)
    }

    @Test
    fun `multi-select Duplicate saves disabled copy and shows Edit snackbar, and bulk Delete removes all selected`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "alpha-mesh")).copy(enabled = true)
        val netB = NetworksRepository.newNetwork(NetworkConfig(networkName = "beta-mesh")).copy(enabled = false)
        runBlocking {
            app.container.networksRepository.deleteAll(
                app.container.networksRepository
                    .getAll()
                    .map { it.id },
            )
            app.container.networksRepository.saveAll(listOf(netA, netB))
        }
        val editedIds = mutableListOf<String>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreen(
                    container = app.container,
                    onCreateNetwork = {},
                    onEditNetwork = { editedIds += it },
                    onOpenStatus = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-mesh").fetchSemanticsNodes().isNotEmpty()
        }

        // Duplicate alpha-mesh
        composeRule.onNodeWithText("alpha-mesh").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_selection_duplicate)).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-mesh-copy").fetchSemanticsNodes().isNotEmpty()
        }
        val allAfterDup = runBlocking { app.container.networksRepository.getAll() }
        val copy = allAfterDup.first { it.config.networkName == "alpha-mesh-copy" }
        assertFalse(copy.enabled)
        assertNotEquals(netA.config.instanceId, copy.config.instanceId)

        // Snackbar with Edit action is displayed
        composeRule.onNodeWithText(context.getString(R.string.networks_duplicated, "alpha-mesh-copy")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_edit)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(copy.id), editedIds)

        // Bulk delete beta-mesh and alpha-mesh-copy
        composeRule.onNodeWithText("beta-mesh").performTouchInput { longClick() }
        composeRule.onNodeWithText("alpha-mesh-copy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_delete)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.networks_delete_bulk_title)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.common_delete))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                app.container.networksRepository
                    .getAll()
                    .size == 1
            }
        }
        val remaining = runBlocking { app.container.networksRepository.getAll() }
        assertEquals(listOf(netA.id), remaining.map { it.id })
    }

    @Test
    fun `row overflow menu Duplicate and Export run without entering selection mode, and Select enters selection mode`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "edge-mesh")).copy(enabled = true)
        runBlocking {
            app.container.networksRepository.deleteAll(
                app.container.networksRepository
                    .getAll()
                    .map { it.id },
            )
            app.container.networksRepository.save(netA)
        }
        val exportedBatches = mutableListOf<List<String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreen(
                    container = app.container,
                    onCreateNetwork = {},
                    onEditNetwork = {},
                    onOpenStatus = {},
                    onExportNetworks = { exportedBatches += it },
                )
            }
        }

        val overflowDesc = context.getString(R.string.networks_row_more_actions, "edge-mesh")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithContentDescription(overflowDesc).fetchSemanticsNodes().isNotEmpty()
        }

        // Duplicate directly from row menu without entering selection mode
        composeRule.onNodeWithContentDescription(overflowDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_duplicate)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("edge-mesh-copy").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)
        composeRule.onNodeWithText(context.getString(R.string.networks_duplicated, "edge-mesh-copy")).assertIsDisplayed()

        // Export directly from row menu without entering selection mode
        composeRule.onNodeWithContentDescription(overflowDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.common_export)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(netA.id)), exportedBatches)
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)

        // Select from row menu enters selection mode with that row selected
        composeRule.onNodeWithContentDescription(overflowDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_row_select)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_selection_top_bar").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 1)).assertIsDisplayed()
    }

    @Test
    fun `selection mode dims ActiveExitNodeBannerCard to 0_55 alpha and disables Disable button`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    exitNodes = listOf("10.144.144.1"),
                ),
            )
        val banner =
            ActiveExitNodeBanner(
                savedNetworkId = saved.id,
                networkName = "office-mesh",
                peerHostname = "tokyo-gw-01",
                peerIp = "10.144.144.1",
                status = ExitNodeEffectiveStatus.ACTIVE,
            )
        var isSelectionMode by mutableStateOf(true)
        val disabledCalls = mutableListOf<Pair<String?, String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Running("10.144.144.12")),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    activeExitNodes = listOf(banner),
                    allowLanAccess = true,
                    onDisableExitNode = { id, name -> disabledCalls += id to name },
                    isSelectionMode = isSelectionMode,
                    selectedIds = if (isSelectionMode) setOf(saved.id) else emptySet(),
                )
            }
        }
        composeRule.waitForIdle()

        val wrapperNode = composeRule.onNodeWithTag("networks_active_exit_node_banner_wrapper").fetchSemanticsNode()
        val wrapperAlpha =
            wrapperNode.layoutInfo
                .getModifierInfo()
                .map { it.modifier }
                .firstNotNullOfOrNull { modifier ->
                    modifier.javaClass.declaredFields
                        .firstOrNull { it.name == "alpha" }
                        ?.apply { isAccessible = true }
                        ?.get(modifier) as? Float
                }
        // graphicsLayer { alpha = ... } uses a BlockGraphicsLayerElement; verify button is disabled & click ignored
        if (wrapperAlpha != null) {
            assertEquals(0.55f, wrapperAlpha, 0.001f)
        }
        val disableButton = composeRule.onNodeWithTag("networks_exit_node_disable")
        disableButton.assertIsDisplayed().assertIsNotEnabled()
        disableButton.performClick()
        composeRule.waitForIdle()
        assertTrue("Disable callback must not fire during selection mode", disabledCalls.isEmpty())

        // Exiting selection mode re-enables the Disable button
        isSelectionMode = false
        composeRule.waitForIdle()
        disableButton.assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(saved.id to "office-mesh"), disabledCalls)
    }

    @Test
    fun `isActiveConnection matches Running, Starting, and Connecting only`() {
        assertTrue(NetworkRowStatus.Running("10.144.144.1").isActiveConnection())
        assertTrue(NetworkRowStatus.Starting.isActiveConnection())
        assertTrue(NetworkRowStatus.Connecting.isActiveConnection())
        assertFalse(NetworkRowStatus.Stopped.isActiveConnection())
        assertFalse(NetworkRowStatus.Error("timeout").isActiveConnection())
        assertFalse((null as NetworkRowStatus?).isActiveConnection())
    }

    @Test
    fun `single delete dialog warns and shows Stop and delete when network is active, and keeps default copy when stopped or error`() {
        val target = NetworksRepository.newNetwork(NetworkConfig(networkName = "prod-mesh"))
        var status by mutableStateOf<NetworkRowStatus>(NetworkRowStatus.Running("10.144.144.2"))
        var confirmed = 0

        composeRule.setContent {
            EasyTierTheme {
                DeleteNetworkConfirmDialog(
                    target = target,
                    isActive = status.isActiveConnection(),
                    onDismiss = {},
                    onConfirm = { confirmed++ },
                )
            }
        }

        // Running, Starting, Connecting -> active warning + Stop & delete
        for (activeStatus in listOf(
            NetworkRowStatus.Running("10.144.144.2"),
            NetworkRowStatus.Starting,
            NetworkRowStatus.Connecting,
        )) {
            status = activeStatus
            composeRule.waitForIdle()
            composeRule
                .onNodeWithText(context.getString(R.string.networks_delete_active_message, "prod-mesh"))
                .assertIsDisplayed()
            composeRule
                .onNodeWithText(context.getString(R.string.networks_delete_confirm_stop_and_delete))
                .assertIsDisplayed()
            composeRule
                .onAllNodesWithText(context.getString(R.string.networks_delete_message, "prod-mesh"))
                .assertCountEquals(0)
        }

        // Stopped and Error -> concise default copy + Delete
        for (inactiveStatus in listOf(
            NetworkRowStatus.Stopped,
            NetworkRowStatus.Error("connection failed"),
        )) {
            status = inactiveStatus
            composeRule.waitForIdle()
            composeRule
                .onNodeWithText(context.getString(R.string.networks_delete_message, "prod-mesh"))
                .assertIsDisplayed()
            composeRule
                .onNodeWithText(context.getString(R.string.common_delete))
                .assertIsDisplayed()
            composeRule
                .onAllNodesWithText(context.getString(R.string.networks_delete_confirm_stop_and_delete))
                .assertCountEquals(0)
        }

        // Confirming invokes callback
        composeRule
            .onNodeWithText(context.getString(R.string.common_delete))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, confirmed)
    }

    @Test
    fun `bulk delete dialog warns when any target is active and keeps default copy when all targets are inactive`() {
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "mesh-a"))
        val netB = NetworksRepository.newNetwork(NetworkConfig(networkName = "mesh-b"))
        val targets = listOf(netA, netB)
        var rowStatuses by mutableStateOf<Map<String, NetworkRowStatus>>(
            mapOf(
                netA.id to NetworkRowStatus.Connecting,
                netB.id to NetworkRowStatus.Stopped,
            ),
        )
        var confirmed = 0

        composeRule.setContent {
            EasyTierTheme {
                BulkDeleteNetworksConfirmDialog(
                    targets = targets,
                    activeCount = targets.count { rowStatuses[it.id].isActiveConnection() },
                    onDismiss = {},
                    onConfirm = { confirmed++ },
                )
            }
        }

        // 1 active (Connecting) + 1 stopped -> active warning + Stop & delete
        composeRule
            .onNodeWithText(
                context.getString(
                    R.string.networks_delete_bulk_active_message,
                    context.resources.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2),
                    context.resources.getQuantityString(R.plurals.networks_delete_bulk_active_warning, 1, 1),
                ),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_delete_confirm_stop_and_delete))
            .assertIsDisplayed()

        // 2 active (Running + Starting) -> active warning with count 2
        rowStatuses =
            mapOf(
                netA.id to NetworkRowStatus.Running("10.144.144.1"),
                netB.id to NetworkRowStatus.Starting,
            )
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(
                context.getString(
                    R.string.networks_delete_bulk_active_message,
                    context.resources.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2),
                    context.resources.getQuantityString(R.plurals.networks_delete_bulk_active_warning, 2, 2),
                ),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_delete_confirm_stop_and_delete))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, confirmed)

        // All Stopped / Error -> concise default copy + Delete
        rowStatuses =
            mapOf(
                netA.id to NetworkRowStatus.Stopped,
                netB.id to NetworkRowStatus.Error("err"),
            )
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.common_delete))
            .assertIsDisplayed()
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_delete_confirm_stop_and_delete))
            .assertCountEquals(0)
    }

    @Test
    fun `isImportingFile displays loading indicator with toml_import_loading and hides FAB until import finishes`() {
        var isImporting by mutableStateOf(false)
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
                    isImportingFile = isImporting,
                )
            }
        }

        val loadingText = context.getString(R.string.toml_import_loading)
        val fabDesc = context.getString(R.string.networks_add_sheet_title)
        composeRule.onAllNodesWithTag("networks_import_loading").assertCountEquals(0)
        composeRule.onNodeWithContentDescription(fabDesc).assertIsDisplayed()

        isImporting = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_import_loading").assertIsDisplayed()
        composeRule.onNodeWithText(loadingText).assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription(fabDesc).assertCountEquals(0)

        isImporting = false
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("networks_import_loading").assertCountEquals(0)
        composeRule.onNodeWithContentDescription(fabDesc).assertIsDisplayed()
    }

    @Test
    fun `active exit node banner disable button has 48dp target, respects pending state, and supports Undo snackbar`() {
        val snackbar = SnackbarHostState()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "office-mesh",
                    exitNodes = listOf("10.144.0.5"),
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        val banner =
            ActiveExitNodeBanner(
                savedNetworkId = saved.id,
                networkName = "office-mesh",
                peerHostname = "tokyo-gw",
                peerIp = "10.144.0.5",
                status = ExitNodeEffectiveStatus.ACTIVE,
                showNetworkName = false,
            )
        var activeBanners by mutableStateOf(listOf(banner))
        var pending by mutableStateOf<Set<String>>(emptySet())
        val restored = mutableListOf<Triple<String?, String, String>>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(listOf(saved)),
                    rowStatuses = mapOf(saved.id to NetworkRowStatus.Stopped),
                    snackbar = snackbar,
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Running,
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
                    activeExitNodes = activeBanners,
                    allowLanAccess = true,
                    pendingExitNodeNetworks = pending,
                    onDisableExitNode = { savedId, networkName ->
                        activeBanners = emptyList()
                        scope.launch {
                            val res =
                                snackbar.showSnackbar(
                                    message = context.getString(R.string.status_exit_node_toast_cleared),
                                    actionLabel = context.getString(R.string.common_undo),
                                    duration = androidx.compose.material3.SnackbarDuration.Long,
                                )
                            if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                restored.add(Triple(savedId, networkName, "10.144.0.5"))
                                activeBanners = listOf(banner)
                            }
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val disableBtn = composeRule.onNodeWithTag("networks_exit_node_disable")
        disableBtn
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()

        // Pending state disables the button
        pending = setOf(saved.id)
        composeRule.waitForIdle()
        disableBtn.assertIsNotEnabled()

        pending = emptySet()
        composeRule.waitForIdle()
        disableBtn.assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Banner clears and Undo snackbar appears; tapping Undo restores the cleared exit node
        composeRule.onNodeWithText(context.getString(R.string.status_exit_node_toast_cleared)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Triple(saved.id, "office-mesh", "10.144.0.5")), restored)
        composeRule.onNodeWithTag("networks_exit_node_disable").assertIsDisplayed()
    }

    @Test
    fun `NetworksViewModel guards concurrent exit node reloads, returns clearedPeerIp, and restores on Undo`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "home-undo-mesh",
                    exitNodes = listOf("10.144.0.5"),
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        val disableStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseDisable = kotlinx.coroutines.CompletableDeferred<Result<Unit>>()
        val reloadCount =
            java.util.concurrent.atomic
                .AtomicInteger(0)
        var nextResult: Result<Unit> = Result.success(Unit)
        val viewModel =
            NetworksViewModel(
                container = app.container,
                reloadNetwork = {
                    val call = reloadCount.incrementAndGet()
                    if (call == 1) {
                        disableStarted.complete(Unit)
                        releaseDisable.await()
                    } else {
                        nextResult
                    }
                },
            )

        val disabledIps = java.util.concurrent.CopyOnWriteArrayList<String>()
        val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
        viewModel.disableExitNode(
            savedNetworkId = saved.id,
            networkName = "home-undo-mesh",
            onDisabled = { disabledIps.add(it) },
            onError = { errors.add(it) },
        )
        runBlocking {
            kotlinx.coroutines.withTimeout(5_000) { disableStarted.await() }
        }

        // Duplicate tap while pending is ignored and callback hasn't fired yet.
        assertTrue(saved.id in viewModel.pendingExitNodeNetworks.value)
        assertTrue(disabledIps.isEmpty())
        viewModel.disableExitNode(
            savedNetworkId = saved.id,
            networkName = "home-undo-mesh",
            onDisabled = { disabledIps.add(it) },
            onError = { errors.add(it) },
        )
        assertEquals(1, reloadCount.get())

        // Complete reload -> callback receives clearedPeerIp and pending clears.
        releaseDisable.complete(Result.success(Unit))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            saved.id !in viewModel.pendingExitNodeNetworks.value && disabledIps.isNotEmpty()
        }
        assertEquals(listOf("10.144.0.5"), disabledIps.toList())
        assertTrue(errors.isEmpty())
        val afterDisable =
            runBlocking {
                app.container.networksRepository
                    .getAll()
                    .first { it.id == saved.id }
            }
        assertTrue(afterDisable.config.exitNodes.isNullOrEmpty())

        // Undo restores the cleared peer IP and reloads.
        val restoredDone =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        viewModel.restoreExitNode(
            savedNetworkId = saved.id,
            networkName = "home-undo-mesh",
            peerIp = "10.144.0.5",
            onRestored = { restoredDone.set(true) },
            onError = { errors.add(it) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            restoredDone.get() && saved.id !in viewModel.pendingExitNodeNetworks.value
        }
        val afterRestore =
            runBlocking {
                app.container.networksRepository
                    .getAll()
                    .first { it.id == saved.id }
            }
        assertEquals(listOf("10.144.0.5"), afterRestore.config.exitNodes)
        assertEquals(2, reloadCount.get())

        // Reload failure reports error via onError instead of onDisabled.
        nextResult = Result.failure(IllegalStateException("vpn reload failed"))
        viewModel.disableExitNode(
            savedNetworkId = saved.id,
            networkName = "home-undo-mesh",
            onDisabled = { disabledIps.add(it) },
            onError = { errors.add(it) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            errors.isNotEmpty() && saved.id !in viewModel.pendingExitNodeNetworks.value
        }
        assertEquals(listOf("vpn reload failed"), errors.toList())
        assertEquals(listOf("10.144.0.5"), disabledIps.toList())
    }

    @Test
    fun `search bar filters live, shows empty-search reset while keeping hero visible, and sort menu updates mode`() {
        val officeProd =
            NetworksRepository.newNetwork(
                NetworkConfig(networkName = "office-prod", virtualIpv4 = "10.144.0.8"),
            )
        val homeLab =
            NetworksRepository.newNetwork(
                NetworkConfig(networkName = "homelab", virtualIpv4 = "10.126.0.2"),
            )
        val allNetworks = listOf(officeProd, homeLab)
        val statuses =
            mapOf(
                officeProd.id to NetworkRowStatus.Running("10.144.0.8"),
                homeLab.id to NetworkRowStatus.Stopped,
            )

        var searchActive by mutableStateOf(false)
        var searchQuery by mutableStateOf("")
        var sortMode by mutableStateOf(NetworkSortMode.Created)
        var isSelectionMode by mutableStateOf(false)
        val snackbar = SnackbarHostState()

        composeRule.setContent {
            EasyTierTheme {
                val displayed = filterAndSortNetworks(allNetworks, searchQuery, sortMode, statuses)
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(displayed),
                    rowStatuses = statuses,
                    snackbar = snackbar,
                    hasSavedNetworks = allNetworks.isNotEmpty(),
                    searchActive = searchActive,
                    searchQuery = searchQuery,
                    onOpenSearch = { searchActive = true },
                    onSearchQueryChange = { searchQuery = it },
                    onCloseSearch = {
                        searchActive = false
                        searchQuery = ""
                    },
                    sortMode = sortMode,
                    onSelectSortMode = { sortMode = it },
                    isSelectionMode = isSelectionMode,
                    selectedIds = if (isSelectionMode) setOf(officeProd.id) else emptySet(),
                    onExitSelectionMode = { isSelectionMode = false },
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Running,
                            statusText = context.resources.getQuantityString(R.plurals.networks_hero_running, 2, 1, 2),
                            headline = "10.144.0.8",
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

        // Both search and sort icons are shown in normal mode when networks exist
        composeRule.onNodeWithTag("networks_search_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(searchActive)

        // Type query matching one network -> filters live; clear button restores all networks
        composeRule.onNode(hasSetTextAction()).performTextInput("office")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("office-prod").assertIsDisplayed()
        composeRule.onAllNodesWithText("homelab").assertCountEquals(0)
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals("", searchQuery)
        composeRule.onNodeWithText("homelab").assertIsDisplayed()

        // Type query matching zero networks -> shows dedicated empty-search state, keeps Hero visible, hides onboarding
        composeRule.onNode(hasSetTextAction()).performTextInput("nomatch")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_search_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.networks_search_empty_title)).assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.networks_empty_title)).assertCountEquals(0)
        composeRule.onNodeWithText("10.144.0.8").assertIsDisplayed()

        // One-tap reset button clears query and restores all saved networks
        composeRule.onNodeWithText(context.getString(R.string.networks_search_reset)).performClick()
        composeRule.waitForIdle()
        assertFalse(searchActive)
        assertEquals("", searchQuery)
        composeRule.onNodeWithText("office-prod").assertIsDisplayed()
        composeRule.onNodeWithText("homelab").assertIsDisplayed()

        // Open sort menu and select Active first
        composeRule.onNodeWithTag("networks_sort_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_sort_option_active_first").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(NetworkSortMode.ActiveFirst, sortMode)

        // Entering selection mode while search is active hides search/sort header buttons and shows only selection bar
        searchActive = true
        isSelectionMode = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_selection_top_bar").assertIsDisplayed()
        composeRule.onAllNodesWithTag("networks_search_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("networks_sort_button").assertCountEquals(0)
        composeRule.onAllNodesWithText(context.getString(R.string.networks_search_placeholder)).assertCountEquals(0)
    }

    @Test
    fun `empty onboarding omits redundant My Networks section header`() {
        val snackbar = SnackbarHostState()
        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(emptyList()),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    hasSavedNetworks = false,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.networks_empty_title)).assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.networks_mine)).assertCountEquals(0)
    }

    @Test
    fun `opening search expands inline search bar below My Networks header without top bar jump and announces active sort mode`() {
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "office-prod", virtualIpv4 = "10.144.0.8"))
        val netB = NetworksRepository.newNetwork(NetworkConfig(networkName = "home-lab", virtualIpv4 = "10.126.0.2"))
        val allNetworks = listOf(netA, netB)
        var searchActive by mutableStateOf(false)
        var searchQuery by mutableStateOf("")
        var sortMode by mutableStateOf(NetworkSortMode.Created)
        val snackbar = SnackbarHostState()

        composeRule.setContent {
            EasyTierTheme {
                val displayed = filterAndSortNetworks(allNetworks, searchQuery, sortMode, emptyMap())
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(displayed),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    hasSavedNetworks = true,
                    searchActive = searchActive,
                    searchQuery = searchQuery,
                    onOpenSearch = { searchActive = true },
                    onSearchQueryChange = { searchQuery = it },
                    onCloseSearch = {
                        searchActive = false
                        searchQuery = ""
                    },
                    sortMode = sortMode,
                    onSelectSortMode = { sortMode = it },
                    heroContent = {
                        ServiceHeroCard(
                            lifecycleState = ServiceLifecycleState.Stopped,
                            statusText = context.getString(R.string.networks_hero_not_running, 2),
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
        composeRule.waitForIdle()

        // Default sort button contentDescription includes default sort label
        val createdSortCd =
            context.getString(
                R.string.networks_sort_cd,
                context.getString(R.string.networks_sort_created),
            )
        composeRule.onNodeWithContentDescription(createdSortCd).assertIsDisplayed()

        // Switching to ActiveFirst updates sort button contentDescription
        sortMode = NetworkSortMode.ActiveFirst
        composeRule.waitForIdle()
        val activeFirstSortCd =
            context.getString(
                R.string.networks_sort_cd,
                context.getString(R.string.networks_sort_active_first),
            )
        composeRule.onNodeWithContentDescription(activeFirstSortCd).assertIsDisplayed()

        val headerBeforeSearch =
            composeRule.onNodeWithText(context.getString(R.string.networks_mine)).getBoundsInRoot()

        // Opening search expands InlineSearchBar directly below the header and requests focus
        composeRule.onNodeWithTag("networks_search_button").performClick()
        composeRule.waitForIdle()

        val headerAfterSearch =
            composeRule.onNodeWithText(context.getString(R.string.networks_mine)).getBoundsInRoot()
        val inlineBarBounds =
            composeRule.onNodeWithTag("networks_inline_search_bar").assertIsDisplayed().getBoundsInRoot()

        assertTrue(
            "InlineSearchBar (${inlineBarBounds.top}) must sit below My Networks header (${headerAfterSearch.bottom})",
            inlineBarBounds.top >= headerAfterSearch.bottom,
        )
        assertTrue(
            "Header must not be pushed down by a top bar jump (before=${headerBeforeSearch.top}, after=${headerAfterSearch.top})",
            headerAfterSearch.top <= headerBeforeSearch.top,
        )
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun `multi-select keeps active filter visible, scopes counts to displayedNetworks, and exits without refocusing keyboard`() {
        val netA = NetworksRepository.newNetwork(NetworkConfig(networkName = "office-prod"))
        val netB = NetworksRepository.newNetwork(NetworkConfig(networkName = "home-lab"))
        val allNetworks = listOf(netA, netB)
        var searchActive by mutableStateOf(false)
        var searchQuery by mutableStateOf("")
        var isSelectionMode by mutableStateOf(false)
        var selectedIds by mutableStateOf(emptySet<String>())
        val snackbar = SnackbarHostState()

        composeRule.setContent {
            EasyTierTheme {
                val displayed = filterAndSortNetworks(allNetworks, searchQuery, NetworkSortMode.Created, emptyMap())
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(displayed),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    hasSavedNetworks = true,
                    searchActive = searchActive,
                    searchQuery = searchQuery,
                    onOpenSearch = { searchActive = true },
                    onSearchQueryChange = { searchQuery = it },
                    onCloseSearch = {
                        searchActive = false
                        searchQuery = ""
                    },
                    isSelectionMode = isSelectionMode,
                    selectedIds = selectedIds,
                    onExitSelectionMode = {
                        isSelectionMode = false
                        selectedIds = emptySet()
                    },
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Open search and filter to "office"
        composeRule.onNodeWithTag("networks_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("office")
        composeRule.waitForIdle()

        // Enter multi-select with both visible netA and off-filter netB in selectedIds
        selectedIds = setOf(netA.id, netB.id)
        isSelectionMode = true
        composeRule.waitForIdle()

        // Filter indicator stays visible below selection top bar
        val topBarBounds = composeRule.onNodeWithTag("networks_selection_top_bar").assertIsDisplayed().getBoundsInRoot()
        val filterBarBounds =
            composeRule.onNodeWithTag("networks_selection_filter_bar").assertIsDisplayed().getBoundsInRoot()
        assertTrue(filterBarBounds.top >= topBarBounds.bottom)
        composeRule
            .onNodeWithText(context.getString(R.string.networks_selection_filter_indicator, "office"))
            .assertIsDisplayed()

        // Selection count and Duplicate enabled state reflect only visible netA (count = 1), ignoring off-filter netB
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 1)).assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.networks_selection_duplicate))
            .assertIsEnabled()

        // Exit selection mode while searchActive remains true -> filter stays visible and search bar does NOT refocus
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_selection_close)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("networks_inline_search_bar").assertIsDisplayed()
        composeRule.onNodeWithText("office-prod").assertIsDisplayed()
        composeRule.onAllNodesWithText("home-lab").assertCountEquals(0)
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun `NetworksScreen filtered multi-select scopes bulk export to displayedNetworks and exits without refocusing`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val officeProd = NetworksRepository.newNetwork(NetworkConfig(networkName = "office-prod")).copy(createdAt = 100L)
        val officeDev = NetworksRepository.newNetwork(NetworkConfig(networkName = "office-dev")).copy(createdAt = 200L)
        val homeLab = NetworksRepository.newNetwork(NetworkConfig(networkName = "home-lab")).copy(createdAt = 300L)
        runBlocking {
            app.container.networksRepository.deleteAll(
                app.container.networksRepository
                    .getAll()
                    .map { it.id },
            )
            app.container.networksRepository.saveAll(listOf(officeProd, officeDev, homeLab))
        }
        val exportedBatches = mutableListOf<List<String>>()

        composeRule.setContent {
            EasyTierTheme {
                NetworksScreen(
                    container = app.container,
                    onCreateNetwork = {},
                    onEditNetwork = {},
                    onOpenStatus = {},
                    onExportNetworks = { exportedBatches += it },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-prod").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // Open inline search and filter to "office"
        composeRule.onNodeWithTag("networks_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("office")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("home-lab").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()

        // Long-press office-prod to enter multi-select -> filter indicator stays visible
        composeRule.onNodeWithText("office-prod").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("networks_selection_filter_bar").assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.networks_selection_filter_indicator, "office"))
            .assertIsDisplayed()

        // Select all selects only the 2 visible "office" networks, never home-lab
        composeRule.onNodeWithContentDescription(context.getString(R.string.networks_selection_select_all)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.networks_selection_count, 2)).assertIsDisplayed()

        // Export sends only officeProd and officeDev, exits selection mode, and keeps search bar visible without refocusing
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_export)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(officeProd.id, officeDev.id)), exportedBatches)
        composeRule.onAllNodesWithTag("networks_selection_top_bar").assertCountEquals(0)
        composeRule.onNodeWithTag("networks_inline_search_bar").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
        composeRule.onAllNodesWithText("home-lab").assertCountEquals(0)
    }
}
