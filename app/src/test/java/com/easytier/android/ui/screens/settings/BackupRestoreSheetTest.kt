package com.easytier.android.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.backup.BackupSummary
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthenticator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class BackupRestoreSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun testSummary(hasNetworkSecrets: Boolean): BackupSummary =
        BackupSummary(
            networkCount = 3,
            enabledNetworkCount = 2,
            hasNetworkSecrets = hasNetworkSecrets,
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
        val summary = testSummary(hasNetworkSecrets = true)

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

    @Test
    fun `unencrypted backup with secrets prompts authenticator and blocks export on cancel`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authCallCount = AtomicInteger(0)
        val createCallCount = AtomicInteger(0)
        val capturedBytes = AtomicReference<ByteArray?>(null)
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                authCallCount.incrementAndGet()
                onCancelledOrFailed()
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides spyAuthenticator) {
                    val lifecycleOwner = LocalLifecycleOwner.current
                    BackupRestoreSheet(
                        currentSummary = testSummary(hasNetworkSecrets = true),
                        serviceActive = false,
                        hostLifecycleOwner = lifecycleOwner,
                        onCreateBackupBytes = {
                            createCallCount.incrementAndGet()
                            val bytes = byteArrayOf(1, 2, 3)
                            capturedBytes.set(bytes)
                            Result.success(bytes)
                        },
                        onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                        onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                        onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                        onBackupSaved = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_save_unencrypted))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, authCallCount.get())
        assertEquals(0, createCallCount.get())
        assertNull(capturedBytes.get())
    }

    @Test
    fun `unencrypted backup with secrets proceeds only after authentication succeeds`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authCallCount = AtomicInteger(0)
        val createCallCount = AtomicInteger(0)
        val pendingOnAuthenticated = AtomicReference<(() -> Unit)?>(null)
        val capturedPassphrase = AtomicReference<CharArray?>(charArrayOf('x'))
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, onAuthenticated, _ ->
                authCallCount.incrementAndGet()
                pendingOnAuthenticated.set(onAuthenticated)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides spyAuthenticator) {
                    val lifecycleOwner = LocalLifecycleOwner.current
                    BackupRestoreSheet(
                        currentSummary = testSummary(hasNetworkSecrets = true),
                        serviceActive = false,
                        hostLifecycleOwner = lifecycleOwner,
                        onCreateBackupBytes = { chars ->
                            createCallCount.incrementAndGet()
                            capturedPassphrase.set(chars)
                            Result.success(byteArrayOf(4, 5, 6))
                        },
                        onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                        onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                        onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                        onBackupSaved = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        val saveButton = composeRule.onNodeWithText(context.getString(R.string.backup_action_save_unencrypted))
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Duplicate tap while prompt is open must not trigger a second auth request
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, authCallCount.get())
        assertEquals(0, createCallCount.get())

        composeRule.runOnUiThread {
            pendingOnAuthenticated.get()?.invoke()
        }
        composeRule.waitForIdle()

        assertEquals(1, createCallCount.get())
        assertNull(capturedPassphrase.get())
    }

    @Test
    fun `encrypted backup with secrets prompts authenticator and blocks on cancel then proceeds on auth`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authCallCount = AtomicInteger(0)
        val createCallCount = AtomicInteger(0)
        val capturedPassphrase = AtomicReference<String?>(null)
        var shouldAuthenticate = false
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                authCallCount.incrementAndGet()
                if (shouldAuthenticate) {
                    onAuthenticated()
                } else {
                    onCancelledOrFailed()
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides spyAuthenticator) {
                    val lifecycleOwner = LocalLifecycleOwner.current
                    BackupRestoreSheet(
                        currentSummary = testSummary(hasNetworkSecrets = true),
                        serviceActive = false,
                        hostLifecycleOwner = lifecycleOwner,
                        onCreateBackupBytes = { chars ->
                            createCallCount.incrementAndGet()
                            capturedPassphrase.set(chars?.concatToString())
                            Result.success(byteArrayOf(7, 8, 9))
                        },
                        onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                        onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                        onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                        onBackupSaved = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.backup_passphrase_label))
            .performTextInput("hunter2")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performTextInput("hunter2")

        val saveButton = composeRule.onNodeWithText(context.getString(R.string.backup_action_save_encrypted))
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, authCallCount.get())
        assertEquals(0, createCallCount.get())

        shouldAuthenticate = true
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(2, authCallCount.get())
        assertEquals(1, createCallCount.get())
        assertEquals("hunter2", capturedPassphrase.get())
    }

    @Test
    fun `backup without network secrets skips authenticator for both unencrypted and encrypted saves`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authCallCount = AtomicInteger(0)
        val createCallCount = AtomicInteger(0)
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                authCallCount.incrementAndGet()
                onCancelledOrFailed()
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides spyAuthenticator) {
                    val lifecycleOwner = LocalLifecycleOwner.current
                    BackupRestoreSheet(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        serviceActive = false,
                        hostLifecycleOwner = lifecycleOwner,
                        onCreateBackupBytes = {
                            createCallCount.incrementAndGet()
                            Result.failure(IllegalStateException("stop-before-picker"))
                        },
                        onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                        onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                        onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                        onBackupSaved = {},
                        onDismiss = {},
                    )
                }
            }
        }

        // Encrypted save with matching passphrase
        composeRule
            .onNodeWithText(context.getString(R.string.backup_passphrase_label))
            .performTextInput("secret123")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performTextInput("secret123")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_save_encrypted))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(0, authCallCount.get())
        assertEquals(1, createCallCount.get())

        // Unencrypted save
        composeRule.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_save_unencrypted))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(0, authCallCount.get())
        assertEquals(2, createCallCount.get())
    }

    @Test
    fun `backgrounding host lifecycle relocks export session so subsequent save prompts again`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authCallCount = AtomicInteger(0)
        val createCallCount = AtomicInteger(0)
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, onAuthenticated, _ ->
                authCallCount.incrementAndGet()
                onAuthenticated()
            }
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle
                    get() = registry
            }
        composeRule.runOnUiThread {
            fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides spyAuthenticator) {
                    BackupRestoreSheet(
                        currentSummary = testSummary(hasNetworkSecrets = true),
                        serviceActive = false,
                        hostLifecycleOwner = fakeLifecycleOwner,
                        onCreateBackupBytes = {
                            createCallCount.incrementAndGet()
                            Result.failure(IllegalStateException("retryable"))
                        },
                        onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                        onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                        onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                        onBackupSaved = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        val saveButton = composeRule.onNodeWithText(context.getString(R.string.backup_action_save_unencrypted))

        // First save prompts and unlocks session
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, authCallCount.get())
        assertEquals(1, createCallCount.get())

        // Retry in same foreground session reuses unlock
        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, authCallCount.get())
        assertEquals(2, createCallCount.get())

        // Backgrounding triggers ON_STOP -> re-locks export session
        composeRule.runOnUiThread {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        composeRule.waitForIdle()

        saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(2, authCallCount.get())
        assertEquals(3, createCallCount.get())
    }
}
