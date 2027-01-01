package com.easytier.android.ui.screens.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.window.DialogProperties
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.CustomHosts
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class DnsSettingsDialogsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testDialogProperties = DialogProperties(usePlatformDefaultWidth = false)

    @Test
    fun `DNS server add dialog validates input, rejects duplicates, and appends valid server`() {
        var servers by mutableStateOf(listOf("tls://dns.alidns.com"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    DnsSettingsContent(
                        dnsServers = servers,
                        onSetDnsServers = { servers = it },
                        onResetDnsServers = {},
                        onBack = {},
                        dialogProperties = testDialogProperties,
                    )
                }
            }
        }

        val addLabel = composeRule.activity.getString(R.string.dns_add_server)
        val okLabel = composeRule.activity.getString(R.string.common_ok)
        val invalidMsg = composeRule.activity.getString(R.string.dns_invalid_snack)
        val dupMsg = composeRule.activity.getString(R.string.dns_dup_snack)

        composeRule.onNodeWithText(addLabel).performClick()
        composeRule.waitForIdle()

        // Invalid DNS server
        composeRule.onNode(hasSetTextAction()).performTextInput("not-a-valid-dns")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(invalidMsg).assertIsDisplayed()
        assertEquals(listOf("tls://dns.alidns.com"), servers)

        // Duplicate DNS server
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("tls://dns.alidns.com")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dupMsg).assertIsDisplayed()
        assertEquals(listOf("tls://dns.alidns.com"), servers)

        // Valid new DNS server
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("https://dns.quad9.net/dns-query")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("tls://dns.alidns.com", "https://dns.quad9.net/dns-query"),
            servers,
        )
    }

    @Test
    fun `DNS server edit dialog updates the selected index`() {
        var servers by mutableStateOf(listOf("tls://dns.alidns.com", "tls://dot.pub"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    DnsSettingsContent(
                        dnsServers = servers,
                        onSetDnsServers = { servers = it },
                        onResetDnsServers = {},
                        onBack = {},
                        dialogProperties = testDialogProperties,
                    )
                }
            }
        }

        val editCd = composeRule.activity.getString(R.string.common_edit_item, "tls://dot.pub")
        val editTitle = composeRule.activity.getString(R.string.dns_edit_title)
        val okLabel = composeRule.activity.getString(R.string.common_ok)

        composeRule.onNodeWithContentDescription(editCd).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(editTitle).assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("udp://1.1.1.1")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("tls://dns.alidns.com", "udp://1.1.1.1"), servers)
    }

    @Test
    fun `custom host add dialog trims entry and rejects canonical duplicates`() {
        var hosts by mutableStateOf(listOf("192.168.1.10 nas.local"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    DnsSettingsContent(
                        dnsServers = listOf("tls://dns.alidns.com"),
                        onSetDnsServers = {},
                        onResetDnsServers = {},
                        onBack = {},
                        customHosts = hosts,
                        onSetCustomHosts = { hosts = it },
                        dialogProperties = testDialogProperties,
                    )
                }
            }
        }

        val addHostLabel = composeRule.activity.getString(R.string.hosts_add_entry)
        val okLabel = composeRule.activity.getString(R.string.common_ok)
        val invalidMsg = composeRule.activity.getString(R.string.hosts_invalid_snack)
        val dupMsg = composeRule.activity.getString(R.string.dns_dup_snack)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(addHostLabel))
        composeRule.onNodeWithText(addHostLabel).performClick()
        composeRule.waitForIdle()

        // Invalid host line
        composeRule.onNode(hasSetTextAction()).performTextInput("not-a-host-line")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(invalidMsg).assertIsDisplayed()

        // Canonical duplicate (uppercase domain, trailing root dot, extra spaces, inline comment)
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("  192.168.1.10   NAS.LOCAL. # home  ")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dupMsg).assertIsDisplayed()
        assertEquals(listOf("192.168.1.10 nas.local"), hosts)

        // Valid entry with surrounding whitespace is trimmed on confirm
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("  10.0.0.2 router.local  ")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("192.168.1.10 nas.local", "10.0.0.2 router.local"), hosts)
    }

    @Test
    fun `custom host edit dialog trims entry and deduplicates against other entries`() {
        var hosts by mutableStateOf(listOf("192.168.1.10 nas.local", "10.0.0.2 router.local"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    DnsSettingsContent(
                        dnsServers = listOf("tls://dns.alidns.com"),
                        onSetDnsServers = {},
                        onResetDnsServers = {},
                        onBack = {},
                        customHosts = hosts,
                        onSetCustomHosts = { hosts = it },
                        dialogProperties = testDialogProperties,
                    )
                }
            }
        }

        val editCd = composeRule.activity.getString(R.string.common_edit_item, "10.0.0.2 router.local")
        val editTitle = composeRule.activity.getString(R.string.hosts_edit_title)
        val okLabel = composeRule.activity.getString(R.string.common_ok)
        val dupMsg = composeRule.activity.getString(R.string.dns_dup_snack)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("10.0.0.2 router.local"))
        composeRule.onNodeWithContentDescription(editCd).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(editTitle).assertIsDisplayed()

        // Canonical duplicate of index 0 is rejected
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("192.168.1.10 NAS.LOCAL")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dupMsg).assertIsDisplayed()
        assertEquals(listOf("192.168.1.10 nas.local", "10.0.0.2 router.local"), hosts)

        // Valid edit with surrounding whitespace is trimmed
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("  10.0.0.3 gateway.local  ")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("192.168.1.10 nas.local", "10.0.0.3 gateway.local"), hosts)
    }

    @Test
    fun `BatchHostsEditDialog validates invalid lines and saves parsed entries`() {
        var confirmed: CustomHosts.BatchParseResult? = null
        var showDialog by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.fillMaxSize()) {
                    if (showDialog) {
                        BatchHostsEditDialog(
                            initialText = "192.168.1.10 nas.local",
                            onDismiss = { showDialog = false },
                            onConfirm = {
                                confirmed = it
                                showDialog = false
                            },
                            parseDispatcher = Dispatchers.Unconfined,
                            properties = testDialogProperties,
                        )
                    }
                }
            }
        }

        composeRule.runOnIdle { showDialog = true }
        composeRule.waitForIdle()

        val title = composeRule.activity.getString(R.string.hosts_batch_edit)
        val helper = composeRule.activity.getString(R.string.hosts_batch_helper)
        val saveLabel = composeRule.activity.getString(R.string.common_save)

        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(helper).assertIsDisplayed()

        // Invalid line displays error and does not invoke onConfirm
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("192.168.1.10 nas.local\nbad_line")
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()

        val expectedError = composeRule.activity.getString(R.string.hosts_batch_invalid_line, 2, "bad_line")
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        assertNull(confirmed)

        // Valid batch with comments and canonical duplicates succeeds
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule
            .onNode(hasSetTextAction())
            .performTextInput("# comment\n192.168.1.10 nas.local\n192.168.1.10 NAS.LOCAL.\n10.0.0.2 router.local")
        composeRule.onNodeWithText(saveLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(
            CustomHosts.BatchParseResult(
                entries = listOf("192.168.1.10 nas.local", "10.0.0.2 router.local"),
                invalidLines = emptyList(),
                skippedCommentCount = 1,
                skippedDuplicateCount = 1,
            ),
            confirmed,
        )
    }
}
