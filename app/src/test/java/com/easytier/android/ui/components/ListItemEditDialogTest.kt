package com.easytier.android.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.CustomHosts
import com.easytier.android.util.DnsServers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
class ListItemEditDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val robolectricDialogProperties = DialogProperties(usePlatformDefaultWidth = false)

    private fun openDialog(content: @Composable () -> Unit) {
        var open by mutableStateOf(false)
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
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
    fun blankSubmission_disablesConfirmAndRejectsImeDone() {
        var confirmed: String? = null

        openDialog {
            ListItemEditDialog(
                title = "Add item",
                label = "Server",
                initialValue = "",
                placeholder = "tcp://1.2.3.4:11010",
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = emptyList(),
                editingIndex = -1,
                validator = null,
                onDismiss = {},
                onConfirm = { confirmed = it },
                properties = robolectricDialogProperties,
            )
        }

        composeRule.onNodeWithText("OK").assertIsNotEnabled()

        composeRule.onNode(hasSetTextAction()).performTextInput("   ")
        composeRule.onNodeWithText("OK").assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction()).performImeAction()
        composeRule.waitForIdle()

        assertNull(confirmed)
    }

    @Test
    fun duplicateCheck_excludesEditingIndexAndRejectsOtherExistingItems() {
        var confirmed: String? = null
        val existing = listOf("tls://223.5.5.5:853", "https://dns.alidns.com/dns-query")

        openDialog {
            ListItemEditDialog(
                title = "Edit DNS",
                label = "DNS server",
                initialValue = existing[0],
                placeholder = DnsServers.DEFAULT_SERVER,
                quickPrefixes = listOf("tls://", "https://", "udp://", "tcp://"),
                monospace = true,
                existingItems = existing,
                editingIndex = 0,
                validator = { value -> if (!DnsServers.isValid(value)) "Invalid DNS" else null },
                onDismiss = {},
                onConfirm = { confirmed = it },
                duplicateError = "Duplicate DNS",
                properties = robolectricDialogProperties,
            )
        }

        // Changing to another existing item shows custom duplicate error and blocks submit.
        composeRule.onNode(hasSetTextAction()).performTextReplacement(existing[1])
        composeRule.onNodeWithText("Duplicate DNS").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)

        // Reverting to the item's own value (at editingIndex = 0) clears error and allows submit.
        composeRule.onNode(hasSetTextAction()).performTextReplacement("  ${existing[0]}  ")
        composeRule.onNodeWithText("Duplicate DNS").assertDoesNotExist()
        composeRule.onNodeWithText("OK").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(existing[0], confirmed)
    }

    @Test
    fun customValidatorAndStyling_rejectsInvalidInputAndSubmitsValidDns() {
        var confirmed: String? = null

        openDialog {
            ListItemEditDialog(
                title = "Add DNS server",
                label = "DNS address",
                initialValue = "",
                placeholder = DnsServers.DEFAULT_SERVER,
                quickPrefixes = listOf("tls://", "https://", "udp://", "tcp://"),
                monospace = true,
                existingItems = emptyList(),
                editingIndex = -1,
                validator = { value -> if (!DnsServers.isValid(value)) "Invalid DNS format" else null },
                onDismiss = {},
                onConfirm = { confirmed = it },
                duplicateError = "Already exists",
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                titleStyle =
                    MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp,
                    ),
                fieldSpacing = 12.dp,
                textFieldShape = RoundedCornerShape(12.dp),
                placeholderFontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                properties = robolectricDialogProperties,
            )
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("not a dns")
        composeRule.onNodeWithText("Invalid DNS format").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)

        composeRule.onNode(hasSetTextAction()).performTextReplacement("tls://1.1.1.1:853")
        composeRule.onNodeWithText("Invalid DNS format").assertDoesNotExist()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertEquals("tls://1.1.1.1:853", confirmed)
    }

    @Test
    fun quickPrefixChips_updatePrefixAndRevalidateLive() {
        var confirmed: String? = null

        openDialog {
            ListItemEditDialog(
                title = "Add DNS server",
                label = "DNS address",
                initialValue = "223.5.5.5:853",
                placeholder = DnsServers.DEFAULT_SERVER,
                quickPrefixes = listOf("tls://", "https://", "udp://", "tcp://"),
                monospace = true,
                existingItems = listOf("udp://223.5.5.5:853"),
                editingIndex = -1,
                validator = { value -> if (!DnsServers.isValid(value)) "Invalid DNS format" else null },
                onDismiss = {},
                onConfirm = { confirmed = it },
                duplicateError = "Duplicate DNS",
                properties = robolectricDialogProperties,
            )
        }

        // Clicking udp:// prepends prefix and triggers live duplicate error.
        composeRule.onNodeWithText("udp://").performClick()
        composeRule.onNodeWithText("Duplicate DNS").assertIsDisplayed()

        // Clicking tls:// replaces udp:// with tls://, clears error, and allows submission.
        composeRule.onNodeWithText("tls://").performClick()
        composeRule.onNodeWithText("Duplicate DNS").assertDoesNotExist()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()

        assertEquals("tls://223.5.5.5:853", confirmed)
    }

    @Test
    fun defaultDuplicateError_usesListDupErrorStringResourceWhenNull() {
        var confirmed: String? = null
        val context: Context = ApplicationProvider.getApplicationContext()
        val expectedDupError = context.getString(R.string.list_dup_error)

        openDialog {
            ListItemEditDialog(
                title = "Add route",
                label = "Routes",
                initialValue = "",
                placeholder = "10.0.0.0/24",
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = listOf("10.0.0.0/24"),
                editingIndex = -1,
                validator = null,
                onDismiss = {},
                onConfirm = { confirmed = it },
                properties = robolectricDialogProperties,
            )
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("10.0.0.0/24")
        composeRule.onNodeWithText(expectedDupError).assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()

        assertNull(confirmed)
    }

    @Test
    fun duplicateCheck_largeListAndDuplicateEntries_excludesOnlyEditingIndex() {
        var confirmed: String? = null
        val largeList =
            buildList {
                add("192.168.1.10 dup.local")
                add("192.168.1.10 dup.local")
                for (i in 0 until 500) {
                    add("10.0.${i / 256}.${i % 256} host-$i.local")
                }
            }
        val targetIndex = 250
        val ownEntry = largeList[targetIndex]
        val otherEntry = largeList[499]

        openDialog {
            ListItemEditDialog(
                title = "Edit host",
                label = "Host",
                initialValue = ownEntry,
                placeholder = "192.168.1.10 nas.local",
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = largeList,
                editingIndex = targetIndex,
                validator = null,
                onDismiss = {},
                onConfirm = { confirmed = it },
                duplicateError = "Duplicate host",
                properties = robolectricDialogProperties,
            )
        }

        // Changing to another existing entry in the large list triggers duplicate error.
        composeRule.onNode(hasSetTextAction()).performTextReplacement(otherEntry)
        composeRule.onNodeWithText("Duplicate host").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)

        // Changing to an entry that appears twice in existingItems also triggers duplicate error.
        composeRule.onNode(hasSetTextAction()).performTextReplacement(largeList[0])
        composeRule.onNodeWithText("Duplicate host").assertIsDisplayed()

        // Reverting to the entry at editingIndex succeeds because editingIndex is excluded.
        composeRule.onNode(hasSetTextAction()).performTextReplacement(ownEntry)
        composeRule.onNodeWithText("Duplicate host").assertDoesNotExist()
        composeRule.onNodeWithText("OK").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(ownEntry, confirmed)
    }

    @Test
    fun normalizeKey_rejectsNormalizedHostDuplicatesAndAllowsEditingOwnEntry() {
        var confirmed: String? = null
        val existing = listOf("192.168.1.10 nas.local", "2001:db8::1 ipv6.local")

        openDialog {
            ListItemEditDialog(
                title = "Edit host",
                label = "Host rule",
                initialValue = existing[0],
                placeholder = CustomHosts.PLACEHOLDER_ENTRY,
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = existing,
                editingIndex = 0,
                validator = { value -> if (!CustomHosts.isValidLine(value)) "Invalid host" else null },
                onDismiss = {},
                onConfirm = { confirmed = it },
                duplicateError = "Duplicate host",
                normalizeKey = { CustomHosts.canonicalKey(it) ?: it.trim() },
                properties = robolectricDialogProperties,
            )
        }

        // Entering a spacing/casing/comment variant of another existing entry triggers duplicate error.
        composeRule.onNode(hasSetTextAction()).performTextReplacement("2001:DB8::1   IPV6.LOCAL. # comment")
        composeRule.onNodeWithText("Duplicate host").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)

        // Updating spacing/comment on the item's own entry (editingIndex = 0) is allowed.
        composeRule.onNode(hasSetTextAction()).performTextReplacement("192.168.1.10  NAS.local # home")
        composeRule.onNodeWithText("Duplicate host").assertDoesNotExist()
        composeRule.onNodeWithText("OK").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("192.168.1.10  NAS.local # home", confirmed)
    }
}
