package com.easytier.android.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsComponentsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun groupedSection_supportsDefaultAndCustomContentPadding() {
        composeRule.setContent {
            EasyTierTheme {
                GroupedSection {
                    Text("Default padded content")
                }
                GroupedSection(contentPadding = PaddingValues(0.dp)) {
                    Text("Zero padded content")
                }
            }
        }

        composeRule.onNodeWithText("Default padded content").assertIsDisplayed()
        composeRule.onNodeWithText("Zero padded content").assertIsDisplayed()
    }

    @Test
    fun settingsSectionLabel_rendersTitle() {
        composeRule.setContent {
            EasyTierTheme {
                SettingsSectionLabel("休眠策略")
            }
        }

        composeRule.onNodeWithText("休眠策略").assertIsDisplayed()
    }

    @Test
    fun backTopBar_rendersTitleAndInvokesOnBack() {
        var backClicked = false
        var backDesc = ""
        composeRule.setContent {
            backDesc =
                androidx.compose.ui.res
                    .stringResource(R.string.common_back)
            EasyTierTheme {
                BackTopBar(
                    title = "DNS 设置",
                    onBack = { backClicked = true },
                )
            }
        }

        composeRule.onNodeWithText("DNS 设置").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(backDesc).performClick()
        assertTrue(backClicked)
    }

    @Test
    fun backTopBar_rendersTrailingActionsAndInvokesCallbacks() {
        var backClicked = false
        var clearClicked = false
        var backDesc = ""
        composeRule.setContent {
            backDesc =
                androidx.compose.ui.res
                    .stringResource(R.string.common_back)
            EasyTierTheme {
                BackTopBar(
                    title = "分应用代理",
                    onBack = { backClicked = true },
                ) {
                    TextButton(onClick = { clearClicked = true }) {
                        Text("清除")
                    }
                }
            }
        }

        composeRule.onNodeWithText("分应用代理").assertIsDisplayed()
        composeRule.onNodeWithText("清除").assertIsDisplayed().performClick()
        assertTrue(clearClicked)

        composeRule.onNodeWithContentDescription(backDesc).performClick()
        assertTrue(backClicked)
    }

    @Test
    fun searchableTopBar_togglesBetweenNormalAndSearchModesAndResetsOnClose() {
        var searchActive by mutableStateOf(false)
        var query by mutableStateOf("")
        val events = mutableListOf<String>()
        var backDesc = ""

        composeRule.setContent {
            backDesc =
                androidx.compose.ui.res
                    .stringResource(R.string.common_back)
            EasyTierTheme {
                SearchableTopBar(
                    searchActive = searchActive,
                    query = query,
                    onQueryChange = {
                        events.add("query:$it")
                        query = it
                    },
                    onCloseSearch = {
                        events.add("close")
                        searchActive = false
                    },
                    placeholder = "搜索配置",
                ) {
                    TextButton(onClick = { searchActive = true }) {
                        Text("打开搜索")
                    }
                }
            }
        }

        composeRule.onNodeWithText("打开搜索").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("搜索配置").assertIsDisplayed()
        composeRule.onNodeWithText("打开搜索").assertDoesNotExist()

        composeRule.onNode(hasSetTextAction()).performTextInput("dns")
        composeRule.waitForIdle()
        assertEquals("dns", query)

        events.clear()
        composeRule.onNodeWithContentDescription(backDesc).performClick()
        composeRule.waitForIdle()

        assertFalse(searchActive)
        assertEquals("", query)
        assertEquals(listOf("close", "query:"), events)
        composeRule.onNodeWithText("打开搜索").assertIsDisplayed()
    }

    @Test
    fun switchRow_preservesSwitchRoleAndTogglesCheckedState() {
        var checked by mutableStateOf(false)
        composeRule.setContent {
            EasyTierTheme {
                SwitchRow(
                    title = "定时休眠",
                    subtitle = "仅在设定时段生效",
                    checked = checked,
                    onCheckedChange = { checked = it },
                )
            }
        }

        val node = composeRule.onNodeWithText("定时休眠")
        node.assertIsDisplayed()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        node.performClick()
        composeRule.waitForIdle()
        assertTrue(checked)

        node.performClick()
        composeRule.waitForIdle()
        assertFalse(checked)
    }

    @Test
    fun radioChoiceDialog_withoutCancelButton_selectsOptionAndPreservesRadioRole() {
        var selectedValue: String? = null
        var cancelLabel = ""
        var offLabel = ""
        var fiveMinLabel = ""
        val options =
            listOf(
                "0" to R.string.idle_sleep_off,
                "5" to R.string.sleep_delay_5m,
            )

        composeRule.setContent {
            cancelLabel =
                androidx.compose.ui.res
                    .stringResource(R.string.common_cancel)
            offLabel =
                androidx.compose.ui.res
                    .stringResource(R.string.idle_sleep_off)
            fiveMinLabel =
                androidx.compose.ui.res
                    .stringResource(R.string.sleep_delay_5m)
            EasyTierTheme {
                RadioChoiceDialog(
                    title = "休眠时长",
                    options = options,
                    selected = "0",
                    onSelect = { selectedValue = it },
                    onDismiss = {},
                    showCancelButton = false,
                )
            }
        }

        composeRule.onNodeWithText("休眠时长").assertIsDisplayed()
        composeRule
            .onNodeWithText(offLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithText(fiveMinLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        assertEquals("5", selectedValue)
        composeRule.onNodeWithText(cancelLabel).assertDoesNotExist()
    }

    @Test
    fun radioChoiceDialog_withCancelButton_invokesOnDismiss() {
        var dismissed = false
        var cancelLabel = ""
        val options =
            listOf(
                "0" to R.string.idle_sleep_off,
                "5" to R.string.sleep_delay_5m,
            )

        composeRule.setContent {
            cancelLabel =
                androidx.compose.ui.res
                    .stringResource(R.string.common_cancel)
            EasyTierTheme {
                RadioChoiceDialog(
                    title = "休眠时长",
                    options = options,
                    selected = "0",
                    onSelect = {},
                    onDismiss = { dismissed = true },
                    showCancelButton = true,
                )
            }
        }

        composeRule.onNodeWithText(cancelLabel).assertIsDisplayed().performClick()
        assertTrue(dismissed)
    }
}
