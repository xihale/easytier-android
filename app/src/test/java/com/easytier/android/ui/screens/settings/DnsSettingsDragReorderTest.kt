package com.easytier.android.ui.screens.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.easytier.android.R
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
class DnsSettingsDragReorderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `ServerRow defers dragOffsetY reads to graphicsLayer without recomposing`() {
        var dragOffsetY by mutableFloatStateOf(0f)
        var isDragging by mutableStateOf(true)
        var compositions = 0
        var providerReads = 0

        composeRule.setContent {
            EasyTierTheme {
                compositions++
                ServerRow(
                    server = "1.1.1.1",
                    isDragging = isDragging,
                    dragOffsetYProvider = {
                        providerReads++
                        dragOffsetY
                    },
                    dragHandleModifier = Modifier,
                    onMeasured = {},
                    onEdit = {},
                    onDelete = {},
                )
            }
        }

        composeRule.waitForIdle()
        val initialCompositions = compositions
        val initialReads = providerReads
        val initialTop =
            composeRule
                .onNodeWithText("1.1.1.1")
                .fetchSemanticsNode()
                .boundsInRoot.top

        // Sub-threshold offset updates must not trigger recomposition.
        composeRule.runOnIdle { dragOffsetY = 12f }
        composeRule.waitForIdle()
        composeRule.runOnIdle { dragOffsetY = 24f }
        composeRule.waitForIdle()

        assertEquals(initialCompositions, compositions)
        assertTrue("Expected graphicsLayer to read updated dragOffsetY", providerReads > initialReads)
        val shiftedTop =
            composeRule
                .onNodeWithText("1.1.1.1")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected translated row to move down (was $initialTop, now $shiftedTop)", shiftedTop > initialTop)

        // Ending drag resets translationY to 0f and stops reading dragOffsetYProvider.
        composeRule.runOnIdle { isDragging = false }
        composeRule.waitForIdle()
        val readsAfterDragEnd = providerReads
        val resetTop =
            composeRule
                .onNodeWithText("1.1.1.1")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertEquals(initialTop, resetTop, 1f)

        composeRule.runOnIdle { dragOffsetY = 40f }
        composeRule.waitForIdle()
        assertEquals(readsAfterDragEnd, providerReads)
    }

    @Test
    fun `dragging a DNS server past half row height swaps and persists order on release`() {
        val persistedOrders = mutableListOf<List<String>>()
        var servers by mutableStateOf(listOf("1.1.1.1", "8.8.8.8", "9.9.9.9"))

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = servers,
                    onSetDnsServers = { updated ->
                        persistedOrders.add(updated)
                        servers = updated
                    },
                    onResetDnsServers = {},
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        val dragHandleCd = composeRule.activity.getString(R.string.dns_drag_reorder_cd)
        val firstTop =
            composeRule
                .onNodeWithText("1.1.1.1")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val secondTop =
            composeRule
                .onNodeWithText("8.8.8.8")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val rowStepPx = secondTop - firstTop
        assertTrue("Expected positive row step", rowStepPx > 0f)

        // Sub-threshold drag should not swap or persist.
        composeRule.onAllNodesWithContentDescription(dragHandleCd, useUnmergedTree = true)[0].performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 4f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Sub-threshold drag must not persist order", persistedOrders.isEmpty())

        // Dragging past half a row height swaps the first and second server and persists on release.
        composeRule.onAllNodesWithContentDescription(dragHandleCd, useUnmergedTree = true)[0].performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, rowStepPx * 0.75f))
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription(dragHandleCd, useUnmergedTree = true)[0].performTouchInput {
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("8.8.8.8", "1.1.1.1", "9.9.9.9")), persistedOrders)
    }
}
