package com.easytier.android.ui.components

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.screens.settings.SleepSettingsContent
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.ui.theme.SurfaceContainerLowest
import com.easytier.android.ui.theme.SurfaceContainerLowestDark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h915dp")
class DialogsAndTimePickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `AppDialogSurface applies DESIGN tokens and inherits light and dark theme overrides`() {
        var darkTheme by mutableStateOf(false)
        var observedShape: Shape? = null
        var observedSurfaceColor: Color? = null
        var observedTonalElevation: Dp? = null

        composeRule.setContent {
            EasyTierTheme(darkTheme = darkTheme) {
                AppDialogSurface(onDismissRequest = {}) {
                    observedShape = MaterialTheme.shapes.large
                    observedSurfaceColor = MaterialTheme.colorScheme.surfaceContainerLowest
                    observedTonalElevation = LocalAbsoluteTonalElevation.current
                    Text("Surface probe")
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Surface probe").assertIsDisplayed()
        assertEquals(RoundedCornerShape(16.dp), observedShape)
        assertEquals(SurfaceContainerLowest, observedSurfaceColor)
        assertEquals(0.dp, observedTonalElevation)

        darkTheme = true
        composeRule.waitForIdle()
        assertEquals(SurfaceContainerLowestDark, observedSurfaceColor)
        assertEquals(0.dp, observedTonalElevation)
    }

    @Test
    fun `AppAlertDialog and shared dialogs render with zero tonal elevation and working callbacks`() {
        var confirmed = false
        var observedTonalElevation: Dp? = null

        composeRule.setContent {
            EasyTierTheme(darkTheme = true) {
                AppAlertDialog(
                    onDismissRequest = {},
                    title = { Text("Shared Alert") },
                    text = {
                        observedTonalElevation = LocalAbsoluteTonalElevation.current
                        Text("Body")
                    },
                    confirmButton = {
                        TextButton(onClick = { confirmed = true }) {
                            Text("OK")
                        }
                    },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Shared Alert").assertIsDisplayed()
        assertEquals(0.dp, observedTonalElevation)
        composeRule.onNodeWithText("OK").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun `StringListEditor renders items and supports quick prefix normalization`() {
        var items by mutableStateOf(listOf("tcp://peer1.example.com:11010"))

        composeRule.setContent {
            EasyTierTheme {
                StringListEditor(
                    label = "Server",
                    items = items,
                    onChange = { items = it },
                    placeholder = "tcp://example.com:11010",
                    quickPrefixes = listOf("tcp://", "udp://"),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("tcp://peer1.example.com:11010").assertIsDisplayed()
        composeRule.onNodeWithText("Add Server").assertIsDisplayed()
        assertEquals("udp://peer1.example.com:11010", applyQuickPrefix("tcp://peer1.example.com:11010", "udp://"))
    }

    @Test
    fun `ConfirmDialog and RadioChoiceDialog render and dispatch actions`() {
        var confirmed = false
        var selectedOption: String? = null
        var showConfirm by mutableStateOf(true)

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                if (showConfirm) {
                    ConfirmDialog(
                        title = "Delete Network",
                        text = "Are you sure?",
                        onConfirm = { confirmed = true },
                        onDismiss = {},
                        destructive = true,
                    )
                } else {
                    RadioChoiceDialog(
                        title = "Choose Theme",
                        options = listOf("light" to R.string.common_ok, "dark" to R.string.common_cancel),
                        selected = "light",
                        onSelect = { selectedOption = it },
                        onDismiss = {},
                        showCancelButton = false,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete Network").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        assertTrue(confirmed)

        showConfirm = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Choose Theme").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals("dark", selectedOption)
    }

    @Test
    fun `OssLicensesDialog navigates to LicenseTextDialog and back`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val title = context.getString(R.string.lic_title)
        val appName = context.getString(R.string.lic_app_name)
        val backLabel = context.getString(R.string.common_back)

        composeRule.setContent {
            EasyTierTheme {
                OssLicensesDialog(onDismiss = {})
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(appName).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(backLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(title).assertIsDisplayed()
    }

    @Test
    fun `AppTimePickerDialog confirms picked time, handles cancel, and toggles clock and input modes`() {
        var pickedTime: Pair<Int, Int>? = null
        var dismissed = false

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                AppTimePickerDialog(
                    title = "Select start time",
                    initialHour = 23,
                    initialMinute = 15,
                    onConfirm = { h, m -> pickedTime = h to m },
                    onDismiss = { dismissed = true },
                    initialShowKeyboardInput = false,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select start time").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_clock").assertIsDisplayed()

        // Toggle to keyboard input mode
        composeRule.onNodeWithContentDescription("Switch to text input").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_input").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Switch to clock").assertIsDisplayed()

        // Update hour and minute via TimeInput fields
        composeRule.onNodeWithText("23").performTextClearance()
        composeRule.onNodeWithText("").performTextInput("07")
        composeRule.onNodeWithText("15").performTextClearance()
        composeRule.onNodeWithText("").performTextInput("45")

        composeRule.onNodeWithTag("app_time_picker_confirm").performClick()
        assertEquals(7 to 45, pickedTime)
        assertFalse(dismissed)

        composeRule.onNodeWithTag("app_time_picker_cancel").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `AppTimePickerDialog defaults to compact TimeInput on Android TV`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)

        composeRule.setContent {
            EasyTierTheme(darkTheme = true) {
                AppTimePickerDialog(
                    initialHour = 22,
                    initialMinute = 30,
                    onConfirm = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_input").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_cancel").assertIsDisplayed()
    }

    @Test
    fun `AppTimePickerDialog defaults to TimeInput when container height is below 560dp`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides testWindowInfo(height = 559.dp)) {
                EasyTierTheme(darkTheme = false) {
                    AppTimePickerDialog(
                        initialHour = 22,
                        initialMinute = 30,
                        onConfirm = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_input").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_clock").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-w800dp-h480dp")
    fun `AppTimePickerDialog defaults to TimeInput on compact Robolectric window height`() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                AppTimePickerDialog(
                    initialHour = 22,
                    initialMinute = 30,
                    onConfirm = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_input").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_clock").assertDoesNotExist()
    }

    @Test
    fun `AppTimePickerDialog defaults to TimePicker at 560dp boundary and above`() {
        var windowHeight by mutableStateOf(560.dp)

        composeRule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides testWindowInfo(height = windowHeight)) {
                EasyTierTheme(darkTheme = false) {
                    AppTimePickerDialog(
                        initialHour = 22,
                        initialMinute = 30,
                        onConfirm = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_clock").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_input").assertDoesNotExist()

        windowHeight = 915.dp
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_clock").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_input").assertDoesNotExist()
    }

    @Test
    fun `AppTimePickerDialog defaults to TimePicker when container height is unmeasured 0dp`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides testWindowInfo(height = 0.dp)) {
                EasyTierTheme(darkTheme = false) {
                    AppTimePickerDialog(
                        initialHour = 22,
                        initialMinute = 30,
                        onConfirm = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_time_picker_clock").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_input").assertDoesNotExist()
    }

    private fun testWindowInfo(
        width: Dp = 411.dp,
        height: Dp,
    ): WindowInfo =
        object : WindowInfo {
            override val isWindowFocused: Boolean = true
            override val containerDpSize: DpSize = DpSize(width, height)
        }

    @Test
    fun `SleepSettingsContent opens Compose AppTimePickerDialog and validates same-time window`() {
        var windowUpdate: Pair<Int, Int>? = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sameTimeError = context.getString(R.string.settings_sleep_schedule_same_time_error)

        composeRule.setContent {
            EasyTierTheme(darkTheme = true) {
                SleepSettingsContent(
                    idleSleepMinutes = 15,
                    sleepScheduleEnabled = true,
                    sleepScheduleStartMinutes = 23 * 60,
                    sleepScheduleEndMinutes = 7 * 60,
                    keepAwakeWhileCharging = false,
                    keepAwakeOnWirelessDebugging = false,
                    onIdleSleepMinutesChange = {},
                    onSleepScheduleEnabledChange = {},
                    onSleepScheduleWindowChange = { start, end -> windowUpdate = start to end },
                    onKeepAwakeWhileChargingChange = {},
                    onKeepAwakeOnWirelessDebuggingChange = {},
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        // Open Start time picker (defaults to 23:00), switch to keyboard input, and pick 07:00 (same as end)
        composeRule.onNodeWithText("23:00").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select start time").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_mode_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("23").performTextClearance()
        composeRule.onNodeWithText("").performTextInput("07")
        composeRule.onNodeWithTag("app_time_picker_confirm").performClick()
        composeRule.waitForIdle()

        assertNull(windowUpdate)
        composeRule.onNodeWithText(sameTimeError).assertIsDisplayed()

        // Open End time picker (07:00) and confirm 07:00 -> valid because start is still 23:00
        composeRule.onNodeWithText("07:00").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select end time").assertIsDisplayed()
        composeRule.onNodeWithTag("app_time_picker_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(23 * 60 to 7 * 60, windowUpdate)
    }

    @Test
    fun `SleepSettingsContent still honors custom onShowTimePicker hook`() {
        var hookCalledWith: Pair<Int, Int>? = null
        var windowUpdate: Pair<Int, Int>? = null

        composeRule.setContent {
            EasyTierTheme {
                SleepSettingsContent(
                    idleSleepMinutes = 15,
                    sleepScheduleEnabled = true,
                    sleepScheduleStartMinutes = 22 * 60 + 30,
                    sleepScheduleEndMinutes = 6 * 60,
                    keepAwakeWhileCharging = false,
                    keepAwakeOnWirelessDebugging = false,
                    onIdleSleepMinutesChange = {},
                    onSleepScheduleEnabledChange = {},
                    onSleepScheduleWindowChange = { start, end -> windowUpdate = start to end },
                    onKeepAwakeWhileChargingChange = {},
                    onKeepAwakeOnWirelessDebuggingChange = {},
                    onBack = {},
                    onShowTimePicker = { hour, minute, onPicked ->
                        hookCalledWith = hour to minute
                        onPicked(21, 15)
                    },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("22:30").performClick()
        composeRule.waitForIdle()

        assertEquals(22 to 30, hookCalledWith)
        assertEquals(21 * 60 + 15 to 6 * 60, windowUpdate)
        composeRule.onNodeWithTag("app_time_picker_dialog").assertDoesNotExist()
    }
}
