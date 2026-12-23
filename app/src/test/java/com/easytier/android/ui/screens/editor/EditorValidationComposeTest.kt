package com.easytier.android.ui.screens.editor

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.ui.components.IntField
import com.easytier.android.ui.components.LongField
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class EditorValidationComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `IntField reports out-of-range error and keeps typed text without reverting value`() {
        var committedValue by mutableStateOf<Int?>(1300)
        var reportedError by mutableStateOf<String?>(null)
        var reportedRaw by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                IntField(
                    value = committedValue,
                    onValueChange = { committedValue = it },
                    label = "MTU",
                    range = 400..1380,
                    allowEmpty = true,
                    fieldKey = ConfigValidator.MTU,
                    externalError = reportedError,
                    rawText = reportedRaw,
                    onRawTextChange = { reportedRaw = it },
                    onErrorChange = { reportedError = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1300").performTextReplacement("9999")
        composeRule.waitForIdle()

        assertEquals(1300, committedValue)
        assertNotNull(reportedError)
        assertEquals("9999", reportedRaw)
        composeRule.onNodeWithText("9999").assertIsDisplayed()
        composeRule.onNodeWithText(reportedError!!).assertIsDisplayed()

        composeRule.onNodeWithText("9999").performTextReplacement("1280")
        composeRule.waitForIdle()

        assertEquals(1280, committedValue)
        assertNull(reportedError)
        assertNull(reportedRaw)
    }

    @Test
    fun `LongField reports parse error on invalid input and allows empty when allowEmpty is true`() {
        var committedValue by mutableStateOf<Long?>(1_000_000L)
        var reportedError by mutableStateOf<String?>(null)
        var reportedRaw by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                LongField(
                    value = committedValue,
                    onValueChange = { committedValue = it },
                    label = "Rate limit",
                    range = 0L..Long.MAX_VALUE,
                    allowEmpty = true,
                    fieldKey = ConfigValidator.RECV_BPS_LIMIT,
                    externalError = reportedError,
                    rawText = reportedRaw,
                    onRawTextChange = { reportedRaw = it },
                    onErrorChange = { reportedError = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1000000").performTextReplacement("abc")
        composeRule.waitForIdle()

        assertEquals(1_000_000L, committedValue)
        assertNotNull(reportedError)
        assertEquals("abc", reportedRaw)
        composeRule.onNodeWithText("abc").assertIsDisplayed()
        composeRule.onNodeWithText(reportedError!!).assertIsDisplayed()

        composeRule.onNodeWithText("abc").performTextReplacement("")
        composeRule.waitForIdle()

        assertNull(committedValue)
        assertNull(reportedError)
        assertNull(reportedRaw)
    }

    @Test
    fun `BasicTab displays static virtualIpv4 error when dhcp is off`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val emptyIpErr = ctx.getString(R.string.editor_err_virtual_ipv4_empty)
        val config = NetworkConfig(networkName = "mesh", dhcp = false, virtualIpv4 = "")
        val validation =
            EditorValidationCallbacks(
                fieldErrors = mapOf(ConfigValidator.VIRTUAL_IPV4 to emptyIpErr),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BasicTab(
                            config = config,
                            update = {},
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(emptyIpErr).assertIsDisplayed()
    }

    @Test
    fun `PortForwardTab displays required inline hint and external validation errors`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dstIpHint = ctx.getString(R.string.editor_pf_dst_ip_hint)
        val dstIpErr = ctx.getString(R.string.editor_err_pf_dst_ip_empty)
        val portErr = ctx.getString(R.string.editor_err_pf_port_range)

        var validation by mutableStateOf(EditorValidationCallbacks())
        val config =
            NetworkConfig(
                networkName = "mesh",
                portForwards = listOf(PortForwardEntry()),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PortForwardTab(
                            config = config,
                            update = {},
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Newly added PortForwardEntry shows required destination IP hint
        composeRule.onNodeWithText(dstIpHint).assertIsDisplayed()

        // When save fails validation, inline errors appear on the offending fields
        validation =
            EditorValidationCallbacks(
                fieldErrors =
                    mapOf(
                        ConfigValidator.pfDstIp(0) to dstIpErr,
                        ConfigValidator.pfBindPort(0) to portErr,
                    ),
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(dstIpErr).assertIsDisplayed()
        composeRule.onNodeWithText(portErr).assertIsDisplayed()
    }
}
