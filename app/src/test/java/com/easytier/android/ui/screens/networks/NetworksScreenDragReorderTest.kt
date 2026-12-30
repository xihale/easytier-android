package com.easytier.android.ui.screens.networks

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class NetworksScreenDragReorderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun savedNetwork(
        id: String,
        name: String,
    ) = SavedNetwork(
        id = id,
        config = NetworkConfig(networkName = name),
        enabled = true,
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
}
