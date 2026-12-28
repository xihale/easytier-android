package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
        val haystacks = buildAppSettingHaystacks(context.resources)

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
        var status by mutableStateOf(
            PermissionsStatus(
                notificationsEnabled = false,
                batteryStatus = BatteryExemptionStatus.Whitelisted,
            ),
        )
        var notificationClicks = 0
        var batteryClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                PermissionsBottomSheet(
                    status = status,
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
        composeRule
            .onNodeWithText("Exempted from battery optimization for reliable background execution")
            .assertIsDisplayed()

        val openButtons = composeRule.onAllNodesWithText("Open settings")
        openButtons.assertCountEquals(2)
        openButtons[0].assertIsEnabled()
        openButtons[1].assertIsEnabled()
        openButtons[0].performSemanticsAction(SemanticsActions.OnClick)
        openButtons[1].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, notificationClicks)
        assertEquals(1, batteryClicks)

        // Simulate status refresh after returning from system settings
        status =
            PermissionsStatus(
                notificationsEnabled = true,
                batteryStatus = BatteryExemptionStatus.CustomRomManualVerify,
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Granted").assertIsDisplayed()
        composeRule.onNodeWithText("Manual check").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "This device's system API cannot verify Unrestricted status automatically; confirm battery settings in App Info",
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Open App Info").assertIsDisplayed()
        composeRule.onNodeWithText("Off").assertDoesNotExist()
        composeRule.onNodeWithText("Unrestricted").assertDoesNotExist()
    }

    @Test
    fun `PermissionsBottomSheet shows neutral checking state and disables actions while loading`() {
        var status by mutableStateOf<PermissionsStatus?>(null)
        var notificationClicks = 0
        var batteryClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                PermissionsBottomSheet(
                    status = status,
                    onOpenNotificationSettings = { notificationClicks++ },
                    onOpenBatterySettings = { batteryClicks++ },
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodesWithText("Checking").assertCountEquals(2)
        composeRule.onNodeWithText("Granted").assertDoesNotExist()
        composeRule.onNodeWithText("Off").assertDoesNotExist()

        val openButtons = composeRule.onAllNodesWithText("Open settings")
        openButtons.assertCountEquals(2)
        openButtons[0].assertIsNotEnabled()
        openButtons[1].assertIsNotEnabled()

        // Once async check completes, buttons enable and actual status renders
        status =
            PermissionsStatus(
                notificationsEnabled = false,
                batteryStatus = BatteryExemptionStatus.NotWhitelisted,
            )
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Checking").assertCountEquals(0)
        composeRule.onAllNodesWithText("Off").assertCountEquals(2)
        composeRule
            .onNodeWithText("Keeps mesh tunnels and SOCKS5 proxy active in the background")
            .assertIsDisplayed()
        openButtons[0].assertIsEnabled()
        openButtons[1].assertIsEnabled()
        assertEquals(0, notificationClicks)
        assertEquals(0, batteryClicks)
    }

    @Test
    fun `PermissionsBottomSheet renders inline error feedback inside the sheet and clears it`() {
        var errorMessage by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                PermissionsBottomSheet(
                    status =
                        PermissionsStatus(
                            notificationsEnabled = true,
                            batteryStatus = BatteryExemptionStatus.NotWhitelisted,
                        ),
                    errorMessage = errorMessage,
                    onOpenNotificationSettings = {},
                    onOpenBatterySettings = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Couldn't open system settings").assertDoesNotExist()

        errorMessage = "Couldn't open system settings"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Couldn't open system settings").assertIsDisplayed()

        errorMessage = null
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Couldn't open system settings").assertDoesNotExist()
    }
}
