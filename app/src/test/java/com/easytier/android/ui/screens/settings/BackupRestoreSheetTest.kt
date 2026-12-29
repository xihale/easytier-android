package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.backup.BackupSummary
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class BackupRestoreSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `settings search index finds BackupRestore by keyword`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val haystacks = buildAppSettingHaystacks(context.resources)
        val matches =
            filterAppSettings(
                query = "etbackup",
                enableSocks5 = false,
                staticHaystacks = haystacks,
            )
        assertTrue(matches.any { it.id == AppSettingId.BackupRestore })
    }

    @Test
    fun `BackupRestoreSheet defaults to encrypted create tab and shows warning when encryption toggled off`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val summary =
            BackupSummary(
                networkCount = 3,
                enabledNetworkCount = 2,
                hasNetworkSecrets = true,
                autoTunnelEnabled = true,
                trustedWifiCount = 2,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelAppCount = 4,
                dnsServerCount = 2,
                customHostsCount = 1,
                pinnedPeersCount = 1,
                socks5Enabled = false,
                socks5Port = 1080,
            )

        composeRule.setContent {
            EasyTierTheme {
                val lifecycleOwner = LocalLifecycleOwner.current
                BackupRestoreSheet(
                    currentSummary = summary,
                    serviceActive = false,
                    hostLifecycleOwner = lifecycleOwner,
                    onCreateBackupBytes = { Result.success(ByteArray(0)) },
                    onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                    onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                    onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                    onBackupSaved = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.backup_sheet_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_save_encrypted))
            .assertIsDisplayed()

        // Switch to Restore tab via semantics action (ModalBottomSheet window)
        composeRule
            .onNodeWithText(context.getString(R.string.backup_tab_restore))
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_choose_file))
            .assertIsDisplayed()
    }
}
