package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.window.DialogProperties
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.DnsServers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class DnsSettingsScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `reset button is disabled on defaults and enabled when modified reordered or empty`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resetLabel = context.getString(R.string.dns_reset_default)
        val resetDoneMessage = context.getString(R.string.dns_reset_done)
        var servers by mutableStateOf(DnsServers.DEFAULT_SERVERS)
        var resetCalls = 0

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = servers,
                    onSetDnsServers = { servers = it },
                    onResetDnsServers = {
                        resetCalls++
                        servers = DnsServers.DEFAULT_SERVERS
                    },
                    onBack = {},
                )
            }
        }

        // Default encrypted DoT servers: reset is disabled
        composeRule.onNodeWithText(resetLabel).assertIsNotEnabled()

        // Reordered default servers: reset is enabled
        servers = DnsServers.DEFAULT_SERVERS.reversed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(resetLabel).assertIsEnabled()

        // Empty list (plain UDP fallback): reset is enabled
        servers = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(resetLabel).assertIsEnabled()

        // Tapping reset restores defaults, disables reset, and shows confirmation snackbar
        composeRule.onNodeWithText(resetLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, resetCalls)
        assertEquals(DnsServers.DEFAULT_SERVERS, servers)
        composeRule.onNodeWithText(resetLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(resetDoneMessage).assertIsDisplayed()
    }

    @Test
    fun `customHosts renders empty, single, multi-item, and duplicate entries without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val emptyLabel = context.getString(R.string.hosts_empty)
        var hosts by mutableStateOf<List<String>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = emptyList(),
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                )
            }
        }

        // Empty state
        composeRule.onNodeWithText(emptyLabel).assertIsDisplayed()

        // Single item
        hosts = listOf("192.168.1.10 nas.local")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(emptyLabel).assertDoesNotExist()
        composeRule.onNodeWithText("192.168.1.10 nas.local").assertIsDisplayed()

        // Multi-item including duplicate strings (must not crash LazyColumn with duplicate keys)
        hosts =
            listOf(
                "192.168.1.10 nas.local",
                "192.168.1.10 nas.local",
                "::1 ipv6.local",
            )
        composeRule.waitForIdle()
        assertEquals(
            2,
            composeRule.onAllNodesWithText("192.168.1.10 nas.local").fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithText("::1 ipv6.local").assertIsDisplayed()
    }

    @Test
    fun `large customHosts list is virtualized in LazyColumn`() {
        val largeHosts =
            List(500) { idx ->
                val c = idx / 250
                val d = (idx % 250) + 1
                "10.0.$c.$d host-$idx.local"
            }

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = emptyList(),
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = largeHosts,
                    onSetCustomHosts = {},
                )
            }
        }

        composeRule.waitForIdle()
        // First host is composed near the top of the hosts section; the 500th host must not be composed eagerly.
        assertTrue(
            composeRule.onAllNodesWithText(largeHosts.first()).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText(largeHosts.last()).fetchSemanticsNodes().isEmpty(),
        )
    }

    private class ManualQueueDispatcher : CoroutineDispatcher() {
        private val pending = CopyOnWriteArrayList<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            pending.add(block)
        }

        fun pendingCount(): Int = pending.size

        fun runAll() {
            while (pending.isNotEmpty()) {
                val task = pending.removeAt(0)
                task.run()
            }
        }
    }

    private val robolectricDialogProperties = DialogProperties(usePlatformDefaultWidth = false)

    private fun openDialog(content: @Composable () -> Unit) {
        var open by mutableStateOf(false)
        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    if (open) {
                        content()
                    }
                }
            }
        }
        composeRule.runOnIdle { open = true }
        composeRule.waitForIdle()
    }

    @Test
    fun `BatchHostsEditDialog parses off main thread, disables repeated saves, and confirms on success`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.common_save)
        val dispatcher = ManualQueueDispatcher()
        var confirmCalls = 0
        var confirmedEntries: List<String>? = null

        openDialog {
            BatchHostsEditDialog(
                initialText = "192.168.1.10 nas.local\n# comment\n::1 ipv6.local",
                onDismiss = {},
                onConfirm = {
                    confirmCalls++
                    confirmedEntries = it
                },
                parseDispatcher = dispatcher,
                properties = robolectricDialogProperties,
            )
        }

        composeRule.onNodeWithText(saveLabel).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Parsing is dispatched asynchronously and repeated clicks are disabled while in flight.
        assertEquals(1, dispatcher.pendingCount())
        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()
        assertEquals(0, confirmCalls)

        dispatcher.runAll()
        composeRule.waitForIdle()

        assertEquals(1, confirmCalls)
        assertEquals(listOf("192.168.1.10 nas.local", "::1 ipv6.local"), confirmedEntries)
    }

    @Test
    fun `BatchHostsEditDialog reports first invalid line error and re-enables save`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.common_save)
        val expectedError = context.getString(R.string.hosts_batch_invalid_line, 2, "not-an-ip bad.local")
        val dispatcher = ManualQueueDispatcher()
        var confirmedEntries: List<String>? = null

        openDialog {
            BatchHostsEditDialog(
                initialText = "192.168.1.10 nas.local",
                onDismiss = {},
                onConfirm = { confirmedEntries = it },
                parseDispatcher = dispatcher,
                properties = robolectricDialogProperties,
            )
        }

        composeRule
            .onNode(hasSetTextAction())
            .performTextReplacement("192.168.1.10 nas.local\nnot-an-ip bad.local")
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, dispatcher.pendingCount())
        dispatcher.runAll()
        composeRule.waitForIdle()

        assertNull(confirmedEntries)
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        composeRule.onNodeWithText(saveLabel).assertIsEnabled()
    }

    @Test
    fun `BatchHostsEditDialog ignores parse result if dismissed while saving`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.common_save)
        val dispatcher = ManualQueueDispatcher()
        var showDialog by mutableStateOf(false)
        var confirmed = false

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    if (showDialog) {
                        BatchHostsEditDialog(
                            initialText = "192.168.1.10 nas.local",
                            onDismiss = { showDialog = false },
                            onConfirm = { confirmed = true },
                            parseDispatcher = dispatcher,
                            properties = robolectricDialogProperties,
                        )
                    }
                }
            }
        }
        composeRule.runOnIdle { showDialog = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dispatcher.pendingCount())

        // Dismiss dialog before async parse completes.
        composeRule.runOnIdle { showDialog = false }
        composeRule.waitForIdle()

        dispatcher.runAll()
        composeRule.waitForIdle()

        assertFalse(confirmed)
    }
}
