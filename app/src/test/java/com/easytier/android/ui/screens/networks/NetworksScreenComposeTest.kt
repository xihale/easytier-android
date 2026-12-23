package com.easytier.android.ui.screens.networks

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.ServiceHeroCard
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
    fun `empty state hides hero switch, header import icon, and FAB while exposing primary create and import actions`() {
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
        // Header Import IconButton hidden
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.common_import))
            .assertCountEquals(0)
        // Icon-only FAB hidden; only one primary "New network" button in the empty state
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.networks_new))
            .assertCountEquals(0)
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_new))
            .assertCountEquals(1)
        // Exactly one Import action in the empty state
        composeRule
            .onAllNodesWithText(context.getString(R.string.networks_import_toml))
            .assertCountEquals(1)

        val emptyHint = context.getString(R.string.networks_empty_hint)
        assertFalse(emptyHint.contains("bottom right", ignoreCase = true))
        composeRule.onNodeWithText(emptyHint).assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.networks_new)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.networks_import_toml)).performClick()
        assertEquals(1, createClicks)
        assertEquals(1, importClicks)
    }

    @Test
    fun `snackbar on non-empty screen appears strictly above the floating action button without overlap`() {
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
                    onCreateNetwork = {},
                    onImportToml = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }

        // Non-empty screen shows header import icon and FAB
        composeRule
            .onAllNodesWithContentDescription(context.getString(R.string.common_import))
            .assertCountEquals(1)
        val fabNode = composeRule.onNodeWithContentDescription(context.getString(R.string.networks_new))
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
}
