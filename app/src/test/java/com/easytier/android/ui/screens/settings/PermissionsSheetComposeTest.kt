package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.BatteryExemptionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class PermissionsSheetComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `permissionsSummarySubtitleRes maps all notification and battery combinations`() {
        assertEquals(
            R.string.settings_permissions_summary_all_ok,
            permissionsSummarySubtitleRes(
                notificationsEnabled = true,
                batteryStatus = BatteryExemptionStatus.Whitelisted,
            ),
        )
        assertEquals(
            R.string.settings_permissions_summary_notifications_off,
            permissionsSummarySubtitleRes(
                notificationsEnabled = false,
                batteryStatus = BatteryExemptionStatus.Whitelisted,
            ),
        )
        assertEquals(
            R.string.settings_permissions_summary_notifications_off,
            permissionsSummarySubtitleRes(
                notificationsEnabled = false,
                batteryStatus = BatteryExemptionStatus.CustomRomManualVerify,
            ),
        )
        assertEquals(
            R.string.settings_permissions_summary_battery_restricted,
            permissionsSummarySubtitleRes(
                notificationsEnabled = true,
                batteryStatus = BatteryExemptionStatus.NotWhitelisted,
            ),
        )
        assertEquals(
            R.string.settings_permissions_summary_battery_manual,
            permissionsSummarySubtitleRes(
                notificationsEnabled = true,
                batteryStatus = BatteryExemptionStatus.CustomRomManualVerify,
            ),
        )
        assertEquals(
            R.string.settings_permissions_summary_both_off,
            permissionsSummarySubtitleRes(
                notificationsEnabled = false,
                batteryStatus = BatteryExemptionStatus.NotWhitelisted,
            ),
        )
    }

    @Test
    fun `settings search finds Permissions for notifications alerts and battery keywords`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val haystacks = buildAppSettingHaystacks(context)

        for (query in listOf("permissions", "notification", "notifications", "alerts", "battery", "unrestricted")) {
            val matches =
                filterAppSettings(
                    query = query,
                    enableSocks5 = false,
                    staticHaystacks = haystacks,
                )
            assertTrue(
                "Expected Permissions to match search query '$query'",
                matches.any { it.id == AppSettingId.Permissions },
            )
        }
    }

    @Test
    fun `PermissionsBottomSheet displays live statuses invokes actions and updates on state change`() {
        var notificationsEnabled by mutableStateOf(false)
        var batteryStatus by mutableStateOf(BatteryExemptionStatus.Whitelisted)
        var notificationClicks = 0
        var batteryClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                PermissionsBottomSheet(
                    notificationsEnabled = notificationsEnabled,
                    batteryStatus = batteryStatus,
                    onOpenNotificationSettings = { notificationClicks++ },
                    onOpenBatterySettings = { batteryClicks++ },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Permissions").assertIsDisplayed()
        composeRule
            .onNodeWithText("System permissions for reliable alerts and background tunnels")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Notifications").assertIsDisplayed()
        composeRule.onNodeWithText("Off").assertIsDisplayed()
        composeRule.onNodeWithText("Battery optimization").assertIsDisplayed()
        composeRule.onNodeWithText("Unrestricted").assertIsDisplayed()

        val openButtons = composeRule.onAllNodesWithText("Open settings")
        openButtons.assertCountEquals(2)
        openButtons[0].performSemanticsAction(SemanticsActions.OnClick)
        openButtons[1].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, notificationClicks)
        assertEquals(1, batteryClicks)

        // Simulate status refresh after returning from system settings
        notificationsEnabled = true
        batteryStatus = BatteryExemptionStatus.CustomRomManualVerify
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Granted").assertIsDisplayed()
        composeRule.onNodeWithText("Manual check").assertIsDisplayed()
        composeRule.onNodeWithText("Off").assertDoesNotExist()
        composeRule.onNodeWithText("Unrestricted").assertDoesNotExist()
    }
}
