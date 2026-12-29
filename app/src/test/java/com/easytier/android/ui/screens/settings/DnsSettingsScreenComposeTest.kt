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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.window.DialogProperties
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.CustomHosts
import com.easytier.android.util.DnsServers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class DnsSettingsScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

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

        // Tapping reset restores defaults, disables reset, and shows confirmation snackbar with Undo
        val undoLabel = context.getString(R.string.common_undo)
        composeRule.onNodeWithText(resetLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, resetCalls)
        assertEquals(DnsServers.DEFAULT_SERVERS, servers)
        composeRule.onNodeWithText(resetLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(resetDoneMessage).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed()
    }

    @Test
    fun `deleting upstream DNS server shows undo snackbar and restores exact previous order`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialServers =
            listOf(
                "tls://223.5.5.5:853",
                "https://1.1.1.1/dns-query",
                "udp://8.8.8.8:53",
            )
        val targetServer = initialServers[1]
        var servers by mutableStateOf(initialServers)

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = servers,
                    onSetDnsServers = { servers = it },
                    onResetDnsServers = { servers = DnsServers.DEFAULT_SERVERS },
                    onBack = {},
                )
            }
        }

        val deleteCd = context.getString(R.string.common_delete_item, targetServer)
        val deletedMsg = context.getString(R.string.dns_deleted_snackbar, targetServer)
        val undoLabel = context.getString(R.string.common_undo)

        composeRule.onNodeWithContentDescription(deleteCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(initialServers[0], initialServers[2]), servers)
        composeRule.onNodeWithText(deletedMsg).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(initialServers, servers)
    }

    @Test
    fun `resetting upstream DNS servers to defaults supports undo snackbar restoring prior list`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resetLabel = context.getString(R.string.dns_reset_default)
        val resetDoneMessage = context.getString(R.string.dns_reset_done)
        val undoLabel = context.getString(R.string.common_undo)
        val customServers =
            listOf(
                "https://1.1.1.1/dns-query",
                "udp://9.9.9.9:53",
            )
        var servers by mutableStateOf(customServers)

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = servers,
                    onSetDnsServers = { servers = it },
                    onResetDnsServers = { servers = DnsServers.DEFAULT_SERVERS },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText(resetLabel).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(DnsServers.DEFAULT_SERVERS, servers)
        composeRule.onNodeWithText(resetDoneMessage).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(customServers, servers)
        composeRule.onNodeWithText(resetLabel).assertIsEnabled()
    }

    @Test
    fun `customHosts renders empty, single, duplicate, and virtualizes 500 entries`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hostsEmptyLabel = context.getString(R.string.hosts_empty)
        var hosts by mutableStateOf<List<String>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                )
            }
        }

        // Empty state
        composeRule.onNodeWithText(hostsEmptyLabel).assertIsDisplayed()

        // Single item
        hosts = listOf("192.168.1.10 single.local")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("192.168.1.10 single.local").assertIsDisplayed()

        // Duplicate host entries must not crash LazyColumn
        hosts = listOf("192.168.1.10 dup.local", "192.168.1.10 dup.local")
        composeRule.waitForIdle()
        assertEquals(2, composeRule.onAllNodesWithText("192.168.1.10 dup.local").fetchSemanticsNodes().size)

        // 500 entries: LazyColumn virtualizes off-screen rows instead of composing all 500
        hosts = List(500) { i -> "10.0.${i / 256}.${i % 256} host-$i.local" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("10.0.0.0 host-0.local").assertIsDisplayed()
        composeRule.onNodeWithText("10.0.1.243 host-499.local").assertDoesNotExist()
    }

    @Test
    fun `BatchHostsEditDialog parses off main thread, disables save while running, and handles error and success`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.common_save)
        val parseDispatcher = StandardTestDispatcher()
        var confirmed: CustomHosts.BatchParseResult? = null

        openDialog {
            BatchHostsEditDialog(
                initialText = "192.168.1.10 nas.local\nbad line",
                onDismiss = {},
                onConfirm = { confirmed = it },
                parseDispatcher = parseDispatcher,
                properties = robolectricDialogProperties,
            )
        }

        // Click Save -> disabled while background parse is queued on parseDispatcher
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()
        assertNull(confirmed)

        // Complete background parse -> shows first invalid line error and re-enables Save
        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
        val expectedError = context.getString(R.string.hosts_batch_invalid_line, 2, "bad line")
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        composeRule.onNodeWithText(saveLabel).assertIsEnabled()
        assertNull(confirmed)

        // Replace with valid entries and save asynchronously
        composeRule.onNode(hasSetTextAction()).performTextReplacement("192.168.1.10 nas.local\n::1 v6.local")
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()

        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
        assertEquals(listOf("192.168.1.10 nas.local", "::1 v6.local"), confirmed?.entries)
    }

    @Test
    fun `BatchHostsEditDialog ignores background parse result if dismissed before completion`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saveLabel = context.getString(R.string.common_save)
        val parseDispatcher = StandardTestDispatcher()
        var showDialog by mutableStateOf(true)
        var confirmed: CustomHosts.BatchParseResult? = null

        openDialog {
            if (showDialog) {
                BatchHostsEditDialog(
                    initialText = "192.168.1.10 nas.local",
                    onDismiss = { showDialog = false },
                    onConfirm = { confirmed = it },
                    parseDispatcher = parseDispatcher,
                    properties = robolectricDialogProperties,
                )
            }
        }

        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()

        // Dismiss dialog before background parse finishes
        showDialog = false
        composeRule.waitForIdle()

        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
        assertNull(confirmed)
    }

    @Test
    fun `deriveMagicDnsStatus derives no-enabled, inactive, partial, and active states from enabled networks only`() {
        assertEquals(MagicDnsStatus.NoEnabledNetworks, deriveMagicDnsStatus(emptyList()))

        // Disabled networks with Magic DNS enabled must be ignored
        val disabledWithMagic =
            SavedNetwork(
                id = "net-disabled",
                config = NetworkConfig(networkName = "disabled", enableMagicDns = true),
                enabled = false,
            )
        assertEquals(MagicDnsStatus.NoEnabledNetworks, deriveMagicDnsStatus(listOf(disabledWithMagic)))

        // Single enabled network with Magic DNS off -> Inactive with singleEnabledNetworkId
        val enabledOff1 =
            SavedNetwork(
                id = "net-1",
                config = NetworkConfig(networkName = "home", enableMagicDns = false),
                enabled = true,
            )
        assertEquals(
            MagicDnsStatus.Inactive(enabledNetworkCount = 1, singleEnabledNetworkId = "net-1"),
            deriveMagicDnsStatus(listOf(disabledWithMagic, enabledOff1)),
        )

        // Multiple enabled networks with Magic DNS off -> Inactive with singleEnabledNetworkId == null
        val enabledOff2 =
            SavedNetwork(
                id = "net-2",
                config = NetworkConfig(networkName = "office", enableMagicDns = false),
                enabled = true,
            )
        assertEquals(
            MagicDnsStatus.Inactive(enabledNetworkCount = 2, singleEnabledNetworkId = null),
            deriveMagicDnsStatus(listOf(enabledOff1, enabledOff2)),
        )

        // Some enabled networks with Magic DNS on and 1 uncovered -> Partial with singleUncoveredNetworkId
        val enabledOn1 =
            SavedNetwork(
                id = "net-3",
                config = NetworkConfig(networkName = "lab", enableMagicDns = true),
                enabled = true,
            )
        assertEquals(
            MagicDnsStatus.Partial(
                activeCount = 1,
                enabledNetworkCount = 2,
                singleUncoveredNetworkId = "net-1",
            ),
            deriveMagicDnsStatus(listOf(disabledWithMagic, enabledOff1, enabledOn1)),
        )

        // Some enabled networks with Magic DNS on and 2+ uncovered -> Partial with singleUncoveredNetworkId == null
        assertEquals(
            MagicDnsStatus.Partial(
                activeCount = 1,
                enabledNetworkCount = 3,
                singleUncoveredNetworkId = null,
            ),
            deriveMagicDnsStatus(listOf(disabledWithMagic, enabledOff1, enabledOff2, enabledOn1)),
        )

        // All enabled networks with Magic DNS on -> Active with counts
        val enabledOn2 =
            SavedNetwork(
                id = "net-4",
                config = NetworkConfig(networkName = "studio", enableMagicDns = true),
                enabled = true,
            )
        assertEquals(
            MagicDnsStatus.Active(activeCount = 2, enabledNetworkCount = 2),
            deriveMagicDnsStatus(listOf(disabledWithMagic, enabledOn1, enabledOn2)),
        )
    }

    @Test
    fun `DnsSettingsContent shows unified title and live Magic DNS banner states with correct navigation actions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = context.getString(R.string.dns_title)
        val inactiveTitle = context.getString(R.string.dns_magic_status_inactive_title)
        val partialTitle = context.getString(R.string.dns_magic_status_partial_title)
        val noEnabledBody = context.getString(R.string.dns_magic_status_no_enabled_body)
        val inactiveBody = context.getString(R.string.dns_magic_status_inactive_body)
        val activeTitle = context.getString(R.string.dns_magic_status_active_title)
        val enableAction = context.getString(R.string.dns_magic_status_action_enable)
        val openNetworksAction = context.getString(R.string.dns_magic_status_action_open_networks)

        assertTrue(title.contains("DNS", ignoreCase = true) && title.contains("hosts", ignoreCase = true))

        var status by mutableStateOf<MagicDnsStatus>(MagicDnsStatus.NoEnabledNetworks)
        var openedEditorId: String? = null
        var openNetworksClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    magicDnsStatus = status,
                    onOpenNetworkEditor = { openedEditorId = it },
                    onOpenNetworks = { openNetworksClicks++ },
                )
            }
        }

        // Top bar title mentions both DNS and hosts
        composeRule.onNodeWithText(title).assertIsDisplayed()

        // 0 enabled networks -> warning banner opens Networks tab
        composeRule.onNodeWithText(inactiveTitle).assertIsDisplayed()
        composeRule.onNodeWithText(noEnabledBody).assertIsDisplayed()
        composeRule.onNodeWithText(openNetworksAction).performClick()
        assertEquals(1, openNetworksClicks)
        assertNull(openedEditorId)

        // 1 enabled network without Magic DNS -> warning banner opens editor/{networkId}
        status = MagicDnsStatus.Inactive(enabledNetworkCount = 1, singleEnabledNetworkId = "net-solo")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(inactiveBody).assertIsDisplayed()
        composeRule.onNodeWithText(enableAction).performClick()
        assertEquals("net-solo", openedEditorId)

        // Multiple enabled networks without Magic DNS -> warning banner opens Networks tab
        status = MagicDnsStatus.Inactive(enabledNetworkCount = 2, singleEnabledNetworkId = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(openNetworksAction).performClick()
        assertEquals(2, openNetworksClicks)

        // Partial state with 1 uncovered network -> warning banner deep-links to that network's editor
        status =
            MagicDnsStatus.Partial(
                activeCount = 1,
                enabledNetworkCount = 2,
                singleUncoveredNetworkId = "net-uncovered",
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithText(partialTitle).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dns_magic_status_partial_body, 1, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(enableAction).performClick()
        assertEquals("net-uncovered", openedEditorId)

        // Partial state with 2+ uncovered networks -> warning banner opens Networks tab
        status =
            MagicDnsStatus.Partial(
                activeCount = 1,
                enabledNetworkCount = 3,
                singleUncoveredNetworkId = null,
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithText(partialTitle).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dns_magic_status_partial_body, 1, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(openNetworksAction).performClick()
        assertEquals(3, openNetworksClicks)

        // Active state -> informational summary with active count, no warning or action
        status = MagicDnsStatus.Active(activeCount = 2, enabledNetworkCount = 2)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(activeTitle).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.dns_magic_status_active_body, 2, 2, 2))
            .assertIsDisplayed()
        composeRule.onNodeWithText(inactiveTitle).assertDoesNotExist()
        composeRule.onNodeWithText(partialTitle).assertDoesNotExist()
        composeRule.onNodeWithText(enableAction).assertDoesNotExist()
        composeRule.onNodeWithText(openNetworksAction).assertDoesNotExist()
    }

    @Test
    fun `DnsSettingsScreen updates Magic DNS banner reactively from networksFlow`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inactiveTitle = context.getString(R.string.dns_magic_status_inactive_title)
        val activeTitle = context.getString(R.string.dns_magic_status_active_title)
        val networksFlow =
            MutableStateFlow(
                listOf(
                    SavedNetwork(
                        id = "net-1",
                        config = NetworkConfig(networkName = "home", enableMagicDns = false),
                        enabled = true,
                    ),
                ),
            )
        var openedEditorId: String? = null

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsScreen(
                    onBack = {},
                    onOpenNetworkEditor = { openedEditorId = it },
                    onOpenNetworks = {},
                    networksFlow = networksFlow,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(inactiveTitle).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dns_magic_status_action_enable)).performClick()
        assertEquals("net-1", openedEditorId)

        networksFlow.value =
            listOf(
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "home", enableMagicDns = true),
                    enabled = true,
                ),
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithText(activeTitle).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.dns_magic_status_active_body, 1, 1, 1))
            .assertIsDisplayed()
        composeRule.onNodeWithText(inactiveTitle).assertDoesNotExist()
    }

    @Test
    fun `BatchHostsEditDialog shows persistent helper text and multi-line error summary`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helperText = context.getString(R.string.hosts_batch_helper)
        val saveLabel = context.getString(R.string.common_save)
        val parseDispatcher = StandardTestDispatcher()
        var confirmed: CustomHosts.BatchParseResult? = null

        openDialog {
            BatchHostsEditDialog(
                initialText = "192.168.1.10 nas.local\nbad line one\nbad line two\nbad line three",
                onDismiss = {},
                onConfirm = { confirmed = it },
                parseDispatcher = parseDispatcher,
                properties = robolectricDialogProperties,
            )
        }

        // Helper text stays visible even when populated
        composeRule.onNodeWithText(helperText).assertIsDisplayed()

        // Save with 3 invalid lines reports line 2 plus "+2 more invalid"
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()

        val expectedError = context.getString(R.string.hosts_batch_invalid_lines, 2, "bad line one", 2)
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        composeRule.onNodeWithText(helperText).assertIsDisplayed()
        assertNull(confirmed)
    }

    @Test
    fun `HostRow uses parameterized labels and supports undo snackbar on delete`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entry1 = "192.168.1.10 nas.local"
        val entry2 = "10.0.0.2 router.lan"
        var hosts by mutableStateOf(listOf(entry1, entry2))

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                )
            }
        }

        val editCd = context.getString(R.string.common_edit_item, entry1)
        val deleteCd = context.getString(R.string.common_delete_item, entry1)
        composeRule.onNodeWithContentDescription(editCd).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(deleteCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(entry2), hosts)
        val deletedMsg = context.getString(R.string.hosts_deleted_snackbar, entry1)
        val undoLabel = context.getString(R.string.common_undo)
        composeRule.onNodeWithText(deletedMsg).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(entry1, entry2), hosts)
    }

    @Test
    fun `batch clear shows undo snackbar and restores previous hosts, while cancel ignores undo`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val batchEditLabel = context.getString(R.string.hosts_batch_edit)
        val saveLabel = context.getString(R.string.common_save)
        val cancelLabel = context.getString(R.string.common_cancel)
        val clearedMsg = context.getString(R.string.hosts_cleared_snackbar)
        val undoLabel = context.getString(R.string.common_undo)
        val parseDispatcher = StandardTestDispatcher()
        val initialHosts = listOf("192.168.1.10 nas.local", "10.0.0.2 router.lan")
        var hosts by mutableStateOf(initialHosts)

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                    batchParseDispatcher = parseDispatcher,
                    dialogProperties = robolectricDialogProperties,
                )
            }
        }

        // Open batch edit, clear text, then cancel -> no change and no snackbar
        composeRule.onNodeWithText(batchEditLabel).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("")
        composeRule.onNodeWithText(cancelLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(initialHosts, hosts)
        composeRule.onNodeWithText(clearedMsg).assertDoesNotExist()

        // Open batch edit, clear text, then save -> clears and shows undo snackbar
        composeRule.onNodeWithText(batchEditLabel).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("")
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()

        assertEquals(emptyList<String>(), hosts)
        composeRule.onNodeWithText(clearedMsg).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(initialHosts, hosts)
    }

    @Test
    fun `batch save shows snackbar when standalone comments and duplicates are skipped`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val batchEditLabel = context.getString(R.string.hosts_batch_edit)
        val saveLabel = context.getString(R.string.common_save)
        val parseDispatcher = StandardTestDispatcher()
        var hosts by mutableStateOf<List<String>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                    batchParseDispatcher = parseDispatcher,
                    dialogProperties = robolectricDialogProperties,
                )
            }
        }

        composeRule.onNodeWithText(batchEditLabel).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement(
            "# standalone comment\n192.168.1.10 nas.local # inline\n192.168.1.10  NAS.LOCAL.",
        )
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()
        parseDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()

        assertEquals(listOf("192.168.1.10 nas.local # inline"), hosts)
        val expectedSkipped =
            formatHostsBatchSkippedMessage(
                resources = context.resources,
                skippedCommentCount = 1,
                skippedDuplicateCount = 1,
            )
        composeRule.onNodeWithText(expectedSkipped).assertIsDisplayed()
    }

    @Test
    fun `add host dialog rejects normalized duplicate variants`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val addEntryLabel = context.getString(R.string.hosts_add_entry)
        val dupMsg = context.getString(R.string.dns_dup_snack)
        val okLabel = context.getString(R.string.common_ok)
        var hosts by mutableStateOf(listOf("192.168.1.10 nas.local"))

        composeRule.setContent {
            EasyTierTheme {
                DnsSettingsContent(
                    dnsServers = DnsServers.DEFAULT_SERVERS,
                    onSetDnsServers = {},
                    onResetDnsServers = {},
                    onBack = {},
                    customHosts = hosts,
                    onSetCustomHosts = { hosts = it },
                    dialogProperties = robolectricDialogProperties,
                )
            }
        }

        composeRule.onNodeWithText(addEntryLabel).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("192.168.1.10   NAS.LOCAL. # dup")
        composeRule.onNodeWithText(dupMsg).assertIsDisplayed()
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("192.168.1.10 nas.local"), hosts)
    }
}
