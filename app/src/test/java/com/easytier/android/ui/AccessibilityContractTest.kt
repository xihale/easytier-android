package com.easytier.android.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.easytier.android.ui.components.CollapsibleCardSection
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.components.StringListEditor
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.screens.settings.SleepSwitchRow
import com.easytier.android.ui.theme.Background
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.ui.theme.OnPrimary
import com.easytier.android.ui.theme.OnTertiary
import com.easytier.android.ui.theme.Primary
import com.easytier.android.ui.theme.PrimaryDark
import com.easytier.android.ui.theme.Secondary
import com.easytier.android.ui.theme.StatusSuccess
import com.easytier.android.ui.theme.StatusSuccessDark
import com.easytier.android.ui.theme.StatusWarning
import com.easytier.android.ui.theme.StatusWarningDark
import com.easytier.android.ui.theme.Surface
import com.easytier.android.ui.theme.Tertiary
import com.easytier.android.ui.theme.TertiaryDark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
class AccessibilityContractTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun switchRow_exposesToggleableStateAndFiresOncePerClick() {
        var checked by mutableStateOf(false)
        var calls = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SwitchRow(
                    title = "Auto start",
                    subtitle = "Launch on boot",
                    checked = checked,
                    onCheckedChange = { next ->
                        calls++
                        checked = next
                    },
                )
            }
        }

        val row = composeRule.onNodeWithText("Auto start")
        row
            .assertIsToggleable()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        row.performClick()
        composeRule.waitForIdle()

        assertEquals(1, calls)
        assertTrue(checked)
        row
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun sleepSwitchRow_exposesToggleableStateAndFiresOncePerClick() {
        var checked by mutableStateOf(true)
        var calls = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SleepSwitchRow(
                    title = "Sleep on screen off",
                    subtitle = "Pause tunnel while idle",
                    checked = checked,
                    onCheckedChange = { next ->
                        calls++
                        checked = next
                    },
                )
            }
        }

        val row = composeRule.onNodeWithText("Sleep on screen off")
        row
            .assertIsToggleable()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        row.performClick()
        composeRule.waitForIdle()

        assertEquals(1, calls)
        assertEquals(false, checked)
        row
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }

    @Test
    fun collapsibleCardSection_exposesButtonRoleAndLocalizedStateDescription_en() {
        var expanded by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                CollapsibleCardSection(
                    title = "Advanced options",
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                ) {
                    Text("Body content")
                }
            }
        }

        val header = composeRule.onNodeWithText("Advanced options")
        header
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        header.performClick()
        composeRule.waitForIdle()

        assertTrue(expanded)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
    fun collapsibleCardSection_exposesLocalizedStateDescription_zh() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                CollapsibleCardSection(
                    title = "高级选项",
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                ) {
                    Text("内容")
                }
            }
        }

        val header = composeRule.onNodeWithText("高级选项")
        header
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))

        header.performClick()
        composeRule.waitForIdle()

        assertEquals(false, expanded)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已收起"))
    }

    @Test
    fun lightThemeForegroundTokens_meetWcagAaContrast_andPreserveDarkTokens() {
        val lightTokens =
            listOf(
                "Primary" to Primary,
                "Secondary" to Secondary,
                "Tertiary" to Tertiary,
                "StatusSuccess" to StatusSuccess,
                "StatusWarning" to StatusWarning,
            )

        for ((name, color) in lightTokens) {
            val onSurface = contrastRatio(color, Surface)
            val onBackground = contrastRatio(color, Background)
            assertTrue("$name on Surface (#FFFFFF) contrast $onSurface < 4.5", onSurface >= 4.5)
            assertTrue("$name on Background (#F5F6F8) contrast $onBackground < 4.5", onBackground >= 4.5)
        }

        assertTrue("OnPrimary on Primary contrast < 4.5", contrastRatio(OnPrimary, Primary) >= 4.5)
        assertTrue("OnTertiary on Tertiary contrast < 4.5", contrastRatio(OnTertiary, Tertiary) >= 4.5)

        // Preserve dark theme tokens unchanged
        assertEquals(Color(0xFF5B9BFF), PrimaryDark)
        assertEquals(Color(0xFF2DD4BF), TertiaryDark)
        assertEquals(Color(0xFF34D399), StatusSuccessDark)
        assertEquals(Color(0xFFFBBF24), StatusWarningDark)
    }

    @Test
    fun inlineSearchBarAndStringListEditor_meet48dpTouchTargets() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                InlineSearchBar(
                    query = "10.0.0.1",
                    onQueryChange = {},
                    onClose = {},
                    placeholder = "Search",
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Clear")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun stringListEditor_addRowAndDeleteButton_meet48dpTouchTargets() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                StringListEditor(
                    label = "Routes",
                    items = listOf("10.0.0.0/24"),
                    onChange = {},
                    addButtonText = "Add route",
                )
            }
        }

        composeRule
            .onNodeWithText("Add route")
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithContentDescription("Delete 10.0.0.0/24")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    private fun contrastRatio(
        c1: Color,
        c2: Color,
    ): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
