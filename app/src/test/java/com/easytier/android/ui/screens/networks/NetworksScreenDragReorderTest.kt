package com.easytier.android.ui.screens.networks

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class NetworksScreenDragReorderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        resetTelevisionMode()
    }

    @After
    fun tearDown() {
        resetTelevisionMode()
    }

    private fun resetTelevisionMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        val uiModeManager = context.getSystemService(UiModeManager::class.java)
        Shadows.shadowOf(uiModeManager).currentModeType = Configuration.UI_MODE_TYPE_NORMAL
        context.resources.configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL
    }

    private fun enableTelevisionMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
    }

    private fun savedNetwork(
        id: String,
        name: String,
        isPinned: Boolean = false,
    ) = SavedNetwork(
        id = id,
        config = NetworkConfig(networkName = name),
        enabled = true,
        isPinned = isPinned,
    )

    @Test
    fun `dragging a network row past half height swaps and persists custom order without sub-threshold swaps`() {
        val persistedOrders = mutableListOf<List<String>>()
        var networks by mutableStateOf(
            listOf(
                savedNetwork("net-1", "Alpha"),
                savedNetwork("net-2", "Beta"),
                savedNetwork("net-3", "Gamma"),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                val snackbar = remember { SnackbarHostState() }
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(networks),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    sortMode = NetworkSortMode.Custom,
                    onSaveCustomOrder = { updated ->
                        persistedOrders.add(updated.map { it.id })
                        networks = updated
                    },
                )
            }
        }

        composeRule.waitForIdle()
        val firstTop =
            composeRule
                .onNodeWithText("Alpha")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val secondTop =
            composeRule
                .onNodeWithText("Beta")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val rowStepPx = secondTop - firstTop
        assertTrue("Expected positive row step", rowStepPx > 0f)

        // Sub-threshold drag moves should not swap or persist.
        composeRule.onNodeWithTag("network_row_drag_handle_net-1", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 4f))
            moveBy(Offset(0f, 4f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Sub-threshold drag must not persist order", persistedOrders.isEmpty())

        // Dragging past half a row height swaps net-1 and net-2 and persists on release.
        composeRule.onNodeWithTag("network_row_drag_handle_net-1", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, rowStepPx * 0.75f))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("network_row_drag_handle_net-1", useUnmergedTree = true).performTouchInput {
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("net-2", "net-1", "net-3")), persistedOrders)
    }

    @Test
    fun `tv mode hides drag handles and reorders within pin groups via overflow menu`() {
        enableTelevisionMode()
        val persistedOrders = mutableListOf<List<String>>()
        var networks by mutableStateOf(
            listOf(
                savedNetwork("pin-1", "Pinned A", isPinned = true),
                savedNetwork("pin-2", "Pinned B", isPinned = true),
                savedNetwork("unpin-1", "Unpinned A", isPinned = false),
                savedNetwork("unpin-2", "Unpinned B", isPinned = false),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                val snackbar = remember { SnackbarHostState() }
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(networks),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    sortMode = NetworkSortMode.Custom,
                    onSaveCustomOrder = { updated ->
                        persistedOrders.add(updated.map { it.id })
                        networks = updated
                    },
                )
            }
        }

        composeRule.waitForIdle()
        val moveUpLabel = composeRule.activity.getString(R.string.networks_a11y_move_up)
        val moveDownLabel = composeRule.activity.getString(R.string.networks_a11y_move_down)

        // Touch-only drag handles must be hidden on TV.
        composeRule.onNodeWithTag("network_row_drag_handle_pin-1", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("network_row_drag_handle_unpin-1", useUnmergedTree = true).assertDoesNotExist()

        // First pinned item can move down, not up.
        composeRule
            .onNodeWithContentDescription(
                composeRule.activity.getString(R.string.networks_row_more_actions, "Pinned A"),
            ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveUpLabel).assertDoesNotExist()
        composeRule.onNodeWithText(moveDownLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("pin-2", "pin-1", "unpin-1", "unpin-2"), persistedOrders.last())

        // After moving down, Pinned A is last in the pinned group: can move up, not down into unpinned.
        composeRule
            .onNodeWithContentDescription(
                composeRule.activity.getString(R.string.networks_row_more_actions, "Pinned A"),
            ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveDownLabel).assertDoesNotExist()
        composeRule.onNodeWithText(moveUpLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("pin-1", "pin-2", "unpin-1", "unpin-2"), persistedOrders.last())

        // First unpinned item can move down, not up into pinned group.
        composeRule
            .onNodeWithContentDescription(
                composeRule.activity.getString(R.string.networks_row_more_actions, "Unpinned A"),
            ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveUpLabel).assertDoesNotExist()
        composeRule.onNodeWithText(moveDownLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("pin-1", "pin-2", "unpin-2", "unpin-1"), persistedOrders.last())
    }

    @Test
    fun `touch drag clamps at pinned boundary and separates pinned and unpinned groups`() {
        val persistedOrders = mutableListOf<List<String>>()
        var networks by mutableStateOf(
            listOf(
                savedNetwork("pin-1", "Pinned A", isPinned = true),
                savedNetwork("pin-2", "Pinned B", isPinned = true),
                savedNetwork("unpin-1", "Unpinned A", isPinned = false),
                savedNetwork("unpin-2", "Unpinned B", isPinned = false),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                val snackbar = remember { SnackbarHostState() }
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(networks),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    sortMode = NetworkSortMode.Custom,
                    onSaveCustomOrder = { updated ->
                        persistedOrders.add(updated.map { it.id })
                        networks = updated
                    },
                )
            }
        }

        composeRule.waitForIdle()
        val pin1Top =
            composeRule
                .onNodeWithText("Pinned A")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val pin2Top =
            composeRule
                .onNodeWithText("Pinned B")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val unpin1Top =
            composeRule
                .onNodeWithText("Unpinned A")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val rowStepPx = pin2Top - pin1Top
        val crossGroupStepPx = unpin1Top - pin2Top
        assertTrue(
            "Expected visible vertical gap between pinned and unpinned groups (rowStep=$rowStepPx, crossGroup=$crossGroupStepPx)",
            crossGroupStepPx > rowStepPx + 8f,
        )

        // Dragging last pinned item downward toward unpinned group must clamp and not swap.
        composeRule.onNodeWithTag("network_row_drag_handle_pin-2", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, rowStepPx))
        }
        composeRule.waitForIdle()
        val clampedPin2Top =
            composeRule
                .onNodeWithText("Pinned B")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue(
            "Expected last pinned item to clamp at boundary (initial=$pin2Top, dragged=$clampedPin2Top)",
            abs(clampedPin2Top - pin2Top) < 6f,
        )
        composeRule.onNodeWithTag("network_row_drag_handle_pin-2", useUnmergedTree = true).performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Cross-group downward drag must not persist", persistedOrders.isEmpty())

        // Dragging first unpinned item upward toward pinned group must clamp and not swap.
        composeRule.onNodeWithTag("network_row_drag_handle_unpin-1", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, -(viewConfiguration.touchSlop + 1f)))
            moveBy(Offset(0f, -rowStepPx))
        }
        composeRule.waitForIdle()
        val clampedUnpin1Top =
            composeRule
                .onNodeWithText("Unpinned A")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue(
            "Expected first unpinned item to clamp at boundary (initial=$unpin1Top, dragged=$clampedUnpin1Top)",
            abs(clampedUnpin1Top - unpin1Top) < 6f,
        )
        composeRule.onNodeWithTag("network_row_drag_handle_unpin-1", useUnmergedTree = true).performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Cross-group upward drag must not persist", persistedOrders.isEmpty())
    }

    @Test
    fun `single item pin groups omit menu move actions and clamp both drag directions`() {
        val persistedOrders = mutableListOf<List<String>>()
        val networks =
            listOf(
                savedNetwork("pin-1", "Only Pinned", isPinned = true),
                savedNetwork("unpin-1", "Only Unpinned", isPinned = false),
            )

        composeRule.setContent {
            EasyTierTheme {
                val snackbar = remember { SnackbarHostState() }
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(networks),
                    rowStatuses = emptyMap(),
                    snackbar = snackbar,
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                    sortMode = NetworkSortMode.Custom,
                    onSaveCustomOrder = { updated ->
                        persistedOrders.add(updated.map { it.id })
                    },
                )
            }
        }

        composeRule.waitForIdle()
        val moveUpLabel = composeRule.activity.getString(R.string.networks_a11y_move_up)
        val moveDownLabel = composeRule.activity.getString(R.string.networks_a11y_move_down)

        // Single pinned item has neither move action in overflow menu.
        composeRule
            .onNodeWithContentDescription(
                composeRule.activity.getString(R.string.networks_row_more_actions, "Only Pinned"),
            ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveUpLabel).assertDoesNotExist()
        composeRule.onNodeWithText(moveDownLabel).assertDoesNotExist()

        // Dragging single pinned item down and up clamps both directions.
        val pinTop =
            composeRule
                .onNodeWithText("Only Pinned")
                .fetchSemanticsNode()
                .boundsInRoot.top
        composeRule.onNodeWithTag("network_row_drag_handle_pin-1", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, 120f))
        }
        composeRule.waitForIdle()
        assertTrue(
            abs(
                composeRule
                    .onNodeWithText("Only Pinned")
                    .fetchSemanticsNode()
                    .boundsInRoot.top - pinTop,
            ) < 6f,
        )
        composeRule.onNodeWithTag("network_row_drag_handle_pin-1", useUnmergedTree = true).performTouchInput {
            moveBy(Offset(0f, -240f))
        }
        composeRule.waitForIdle()
        assertTrue(
            abs(
                composeRule
                    .onNodeWithText("Only Pinned")
                    .fetchSemanticsNode()
                    .boundsInRoot.top - pinTop,
            ) < 6f,
        )
        composeRule.onNodeWithTag("network_row_drag_handle_pin-1", useUnmergedTree = true).performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Single-item group drag must not persist", persistedOrders.isEmpty())
    }
}
