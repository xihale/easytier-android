package com.easytier.android.ui.screens.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SleepSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `equal start and end selections do not overwrite valid window and show validation error`() {
        var startMinutes by mutableIntStateOf(23 * 60)
        var endMinutes by mutableIntStateOf(7 * 60)
        var windowUpdates = 0
        var nextPick: Pair<Int, Int> = 7 to 0

        composeRule.setContent {
            EasyTierTheme {
                SleepSettingsContent(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = true,
                    sleepScheduleStartMinutes = startMinutes,
                    sleepScheduleEndMinutes = endMinutes,
                    keepAwakeWhileCharging = true,
                    keepAwakeOnWirelessDebugging = true,
                    onIdleSleepMinutesChange = {},
                    onSleepScheduleEnabledChange = {},
                    onSleepScheduleWindowChange = { newStart, newEnd ->
                        windowUpdates++
                        startMinutes = newStart
                        endMinutes = newEnd
                    },
                    onKeepAwakeWhileChargingChange = {},
                    onKeepAwakeOnWirelessDebuggingChange = {},
                    onBack = {},
                    onShowTimePicker = { _, _, onPicked ->
                        onPicked(nextPick.first, nextPick.second)
                    },
                )
            }
        }

        // Sleep description mentions unlock-based resume
        composeRule
            .onNodeWithText("unlock the device", substring = true)
            .assertIsDisplayed()

        // Picking Start == End (07:00) is rejected and preserves 23:00 - 07:00
        nextPick = 7 to 0
        composeRule.onNodeWithText("Start").performClick()
        composeRule.waitForIdle()

        assertEquals(0, windowUpdates)
        assertEquals(23 * 60, startMinutes)
        assertEquals(7 * 60, endMinutes)
        composeRule
            .onNodeWithText("Start and end times must be different", substring = true)
            .assertIsDisplayed()

        // Picking End == Start (23:00) is also rejected
        nextPick = 23 to 0
        composeRule.onNodeWithText("End").performClick()
        composeRule.waitForIdle()

        assertEquals(0, windowUpdates)
        assertEquals(23 * 60, startMinutes)
        assertEquals(7 * 60, endMinutes)
        composeRule
            .onNodeWithText("Start and end times must be different", substring = true)
            .assertIsDisplayed()

        // Picking a valid End time (06:30) updates the window
        nextPick = 6 to 30
        composeRule.onNodeWithText("End").performClick()
        composeRule.waitForIdle()

        assertEquals(1, windowUpdates)
        assertEquals(23 * 60, startMinutes)
        assertEquals(6 * 60 + 30, endMinutes)
        composeRule.onNodeWithText("06:30").assertIsDisplayed()
    }

    @Test
    fun `persisted equal start and end window shows inline notice until fixed or disabled`() {
        var scheduleEnabled by mutableStateOf(true)
        var startMinutes by mutableIntStateOf(8 * 60)
        var endMinutes by mutableIntStateOf(8 * 60)
        var nextPick: Pair<Int, Int> = 22 to 0

        composeRule.setContent {
            EasyTierTheme {
                SleepSettingsContent(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = scheduleEnabled,
                    sleepScheduleStartMinutes = startMinutes,
                    sleepScheduleEndMinutes = endMinutes,
                    keepAwakeWhileCharging = true,
                    keepAwakeOnWirelessDebugging = true,
                    onIdleSleepMinutesChange = {},
                    onSleepScheduleEnabledChange = { scheduleEnabled = it },
                    onSleepScheduleWindowChange = { newStart, newEnd ->
                        startMinutes = newStart
                        endMinutes = newEnd
                    },
                    onKeepAwakeWhileChargingChange = {},
                    onKeepAwakeOnWirelessDebuggingChange = {},
                    onBack = {},
                    onShowTimePicker = { _, _, onPicked ->
                        onPicked(nextPick.first, nextPick.second)
                    },
                )
            }
        }

        // Inline notice is shown for persisted equal-time schedule
        composeRule
            .onNodeWithText("Start and end times are the same", substring = true)
            .assertIsDisplayed()

        // Picking a different Start time fixes the schedule and hides the notice
        nextPick = 22 to 0
        composeRule.onNodeWithText("Start").performClick()
        composeRule.waitForIdle()

        assertEquals(22 * 60, startMinutes)
        assertEquals(8 * 60, endMinutes)
        composeRule
            .onNodeWithText("Start and end times are the same", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `persisted equal start and end window hides inline notice when schedule is disabled`() {
        composeRule.setContent {
            EasyTierTheme {
                SleepSettingsContent(
                    idleSleepMinutes = 10,
                    sleepScheduleEnabled = false,
                    sleepScheduleStartMinutes = 8 * 60,
                    sleepScheduleEndMinutes = 8 * 60,
                    keepAwakeWhileCharging = true,
                    keepAwakeOnWirelessDebugging = true,
                    onIdleSleepMinutesChange = {},
                    onSleepScheduleEnabledChange = {},
                    onSleepScheduleWindowChange = { _, _ -> },
                    onKeepAwakeWhileChargingChange = {},
                    onKeepAwakeOnWirelessDebuggingChange = {},
                    onBack = {},
                )
            }
        }

        composeRule
            .onNodeWithText("Start and end times are the same", substring = true)
            .assertDoesNotExist()
    }
}
