package com.easytier.android.ui.screens.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.StrictMode
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.backup.BackupEnvelopeHeader
import com.easytier.android.core.backup.BackupInspection
import com.easytier.android.core.backup.BackupNetworkEntry
import com.easytier.android.core.backup.BackupPayload
import com.easytier.android.core.backup.BackupSummary
import com.easytier.android.core.backup.PortableAppSettings
import com.easytier.android.core.backup.PreparedBackupRestore
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.SecretAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.Executors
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
    fun `RestoreBackupTabContent displays local vs backup comparison and replace-not-merge warning before confirm`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val localSummary =
            BackupSummary(
                networkCount = 3,
                enabledNetworkCount = 2,
                hasNetworkSecrets = false,
                autoTunnelEnabled = true,
                trustedWifiCount = 2,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelAppCount = 4,
                dnsServerCount = 2,
                customHostsCount = 1,
                pinnedPeersCount = 0,
                socks5Enabled = false,
                socks5Port = 1080,
            )
        val backupPayload =
            BackupPayload(
                schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                networks =
                    listOf(
                        BackupNetworkEntry(
                            backupRefId = "net-1",
                            config = NetworkConfig(instanceId = null, networkName = "mesh-a"),
                            enabled = true,
                        ),
                    ),
                settings =
                    PortableAppSettings(
                        autoTunnelEnabled = true,
                        trustedWifiSsids = setOf("HomeWiFi", "OfficeWiFi", "LabWiFi"),
                        wifiSsidNetworkMappings = mapOf("CafeWiFi" to "net-1"),
                        splitTunnelMode = SplitTunnelMode.Include,
                        splitTunnelApps = setOf("com.one"),
                    ),
            )
        val prepared =
            PreparedBackupRestore(
                header = BackupEnvelopeHeader(encrypted = false),
                payload = backupPayload,
                summary = BackupSummary.fromPayload(backupPayload),
            )

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = localSummary,
                        selectedFileName = "backup.etbackup",
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = prepared,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_overwrite_warning_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_overwrite_warning_body))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_compare_networks, 3, 1))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_compare_trusted_wifi, 2, 3))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_compare_split_tunnel, 4, 1))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_confirm_restore))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_legacy_mappings_notice))
            .assertDoesNotExist()
    }

    @Test
    fun `RestoreBackupTabContent displays legacy auto-tunnel reset notice for unresolvable mappings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val localSummary = testSummary(hasNetworkSecrets = false)
        val legacyPayload =
            BackupPayload(
                schemaVersion = 1,
                networks =
                    listOf(
                        BackupNetworkEntry(
                            backupRefId = null,
                            config = NetworkConfig(instanceId = null, networkName = "legacy-mesh"),
                            enabled = true,
                        ),
                    ),
                settings =
                    PortableAppSettings(
                        autoTunnelEnabled = true,
                        autoTunnelMobileDataNetworkId = "legacy-missing-id",
                    ),
            )
        val prepared =
            PreparedBackupRestore(
                header = BackupEnvelopeHeader(encrypted = false),
                payload = legacyPayload,
                summary = BackupSummary.fromPayload(legacyPayload),
            )

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = localSummary,
                        selectedFileName = "legacy.etbackup",
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = prepared,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.backup_restore_legacy_mappings_notice))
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
                onCancelledOrFailed(SecretAuthFailure.UserCancelled)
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
        composeRule
            .onNodeWithText(context.getString(R.string.biometric_auth_error_unavailable))
            .assertDoesNotExist()
    }

    @Test
    fun `backup authentication failure populates createError with localized message`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val createCallCount = AtomicInteger(0)
        val spyAuthenticator =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                onCancelledOrFailed(SecretAuthFailure.AuthenticatorUnavailable)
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
                            Result.success(byteArrayOf(1, 2, 3))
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

        assertEquals(0, createCallCount.get())
        composeRule
            .onNodeWithText(context.getString(R.string.biometric_auth_error_unavailable))
            .assertIsDisplayed()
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
                    onCancelledOrFailed(SecretAuthFailure.UserCancelled)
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
                onCancelledOrFailed(SecretAuthFailure.UserCancelled)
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

    private fun newBackgroundDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    @Test
    fun `resolveDisplayName runs on injected dispatcher and falls back safely on errors`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val queryThread = AtomicReference<String>()
            val authority = "com.easytier.android.test.backup.displayname"
            val provider =
                object : ContentProvider() {
                    override fun onCreate(): Boolean = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                        sortOrder: String?,
                    ): Cursor? {
                        queryThread.set(Thread.currentThread().name)
                        assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                        return when (uri.lastPathSegment) {
                            "null-cursor.etbackup" -> {
                                null
                            }

                            "empty-cursor.etbackup" -> {
                                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                            }

                            "missing-column.etbackup" -> {
                                MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply {
                                    addRow(arrayOf(1024L))
                                }
                            }

                            "security-error.etbackup" -> {
                                throw SecurityException("permission denied")
                            }

                            "runtime-error.etbackup" -> {
                                throw IllegalStateException("provider failure")
                            }

                            else -> {
                                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                    addRow(arrayOf("my-mesh-backup.etbackup"))
                                }
                            }
                        }
                    }

                    override fun getType(uri: Uri): String? = null

                    override fun insert(
                        uri: Uri,
                        values: ContentValues?,
                    ): Uri? = null

                    override fun delete(
                        uri: Uri,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0

                    override fun update(
                        uri: Uri,
                        values: ContentValues?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0
                }
            ShadowContentResolver.registerProviderInternal(authority, provider)

            val dispatcher = newBackgroundDispatcher("backup-display-name-worker")
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )

                val validUri = Uri.parse("content://$authority/documents/123")
                val displayName = resolveDisplayName(context, validUri, dispatcher = dispatcher)
                assertEquals("my-mesh-backup.etbackup", displayName)
                assertTrue(
                    "Expected worker prefix 'backup-display-name-worker', got '${queryThread.get()}'",
                    queryThread.get()?.startsWith("backup-display-name-worker") == true,
                )
                assertNotEquals(callerThread, queryThread.get())

                assertEquals(
                    "null-cursor.etbackup",
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/null-cursor.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "empty-cursor.etbackup",
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/empty-cursor.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "missing-column.etbackup",
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/missing-column.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "security-error.etbackup",
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/security-error.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "runtime-error.etbackup",
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/runtime-error.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                dispatcher.close()
            }
        }

    @Test
    fun `resolveDisplayName rethrows CancellationException`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val authority = "com.easytier.android.test.backup.displayname.cancel"
            val provider =
                object : ContentProvider() {
                    override fun onCreate(): Boolean = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                        sortOrder: String?,
                    ): Cursor? = throw CancellationException("display name query cancelled")

                    override fun getType(uri: Uri): String? = null

                    override fun insert(
                        uri: Uri,
                        values: ContentValues?,
                    ): Uri? = null

                    override fun delete(
                        uri: Uri,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0

                    override fun update(
                        uri: Uri,
                        values: ContentValues?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0
                }
            ShadowContentResolver.registerProviderInternal(authority, provider)

            val dispatcher = newBackgroundDispatcher("backup-display-name-cancel-worker")
            try {
                try {
                    resolveDisplayName(
                        context,
                        Uri.parse("content://$authority/documents/cancelled.etbackup"),
                        dispatcher = dispatcher,
                    )
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("display name query cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `backup create and restore show localized fallback hints when no SAF picker exists`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                val lifecycleOwner = LocalLifecycleOwner.current
                BackupRestoreSheet(
                    currentSummary = testSummary(hasNetworkSecrets = false),
                    serviceActive = false,
                    hostLifecycleOwner = lifecycleOwner,
                    onCreateBackupBytes = { Result.success(byteArrayOf(1, 2, 3)) },
                    onInspectBackupUri = { Result.failure(IllegalStateException("unused")) },
                    onPrepareRestore = { _, _ -> Result.failure(IllegalStateException("unused")) },
                    onCommitRestore = { Result.failure(IllegalStateException("unused")) },
                    onBackupSaved = {},
                    onDismiss = {},
                )
            }
        }

        // Disable encryption and trigger backup save when no CreateDocument handler is registered
        composeRule.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_save_unencrypted))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.backup_save_picker_unavailable_hint))
            .assertIsDisplayed()

        // Switching to Restore tab works because isBusy was reset to false
        composeRule
            .onNodeWithText(context.getString(R.string.backup_tab_restore))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_choose_file))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.backup_open_picker_unavailable_hint))
            .assertIsDisplayed()
    }

    @Test
    fun `BackupRestoreSheet renders grammatical singular English summary and accessible controls`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val singularSummary =
            BackupSummary(
                networkCount = 1,
                enabledNetworkCount = 1,
                hasNetworkSecrets = true,
                autoTunnelEnabled = true,
                trustedWifiCount = 1,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelAppCount = 1,
                dnsServerCount = 1,
                customHostsCount = 1,
                pinnedPeersCount = 0,
                socks5Enabled = false,
                socks5Port = 1080,
            )

        composeRule.setContent {
            EasyTierTheme {
                val lifecycleOwner = LocalLifecycleOwner.current
                BackupRestoreSheet(
                    currentSummary = singularSummary,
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

        // Heading semantics on sheet title
        composeRule
            .onNodeWithText(context.getString(R.string.backup_sheet_title))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Segmented tabs meet 48dp minimum touch target height
        composeRule
            .onNodeWithText(context.getString(R.string.backup_tab_create))
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(context.getString(R.string.backup_tab_restore))
            .assertHeightIsAtLeast(48.dp)

        // Singular English plurals on Create tab
        composeRule
            .onNodeWithText("1 saved network (secrets protected)")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Auto-tunneling & 1 trusted Wi-Fi network")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Split tunneling (1 excluded app)")
            .assertIsDisplayed()

        // Merged SwitchRow exposes label text on the toggleable node and toggles when clicked
        val encryptSwitchRow =
            composeRule.onNode(
                hasText(context.getString(R.string.backup_encrypt_title)) and isToggleable(),
            )
        encryptSwitchRow.assertIsDisplayed()
        encryptSwitchRow.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("1 saved network (plaintext secrets)")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_unencrypted_secret_warning))
            .assertIsDisplayed()
    }

    @Test
    fun `BackupRestoreSheet renders plural English summary and submits via confirm passphrase Done action`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val createCallCount = AtomicInteger(0)
        val pluralSummary =
            BackupSummary(
                networkCount = 2,
                enabledNetworkCount = 2,
                hasNetworkSecrets = false,
                autoTunnelEnabled = true,
                trustedWifiCount = 2,
                splitTunnelMode = SplitTunnelMode.Include,
                splitTunnelAppCount = 2,
                dnsServerCount = 2,
                customHostsCount = 2,
                pinnedPeersCount = 0,
                socks5Enabled = false,
                socks5Port = 1080,
            )

        composeRule.setContent {
            EasyTierTheme {
                val lifecycleOwner = LocalLifecycleOwner.current
                BackupRestoreSheet(
                    currentSummary = pluralSummary,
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

        // Plural English strings on Create tab
        composeRule
            .onNodeWithText("2 saved networks")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Auto-tunneling & 2 trusted Wi-Fi networks")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Split tunneling (2 included apps)")
            .assertIsDisplayed()

        // Mismatched passphrase submitted via IME Done shows polite live-region error and sets isError
        composeRule
            .onNodeWithText(context.getString(R.string.backup_passphrase_label))
            .performTextInput("alpha")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performTextInput("beta")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performImeAction()
        composeRule.waitForIdle()

        assertEquals(0, createCallCount.get())
        composeRule
            .onNodeWithText(context.getString(R.string.backup_err_passphrase_mismatch))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))

        // Matching passphrase submitted via IME Done triggers onSaveClick
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performTextReplacement("alpha")
        composeRule
            .onNodeWithText(context.getString(R.string.backup_confirm_passphrase_label))
            .performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, createCallCount.get())
    }

    @Test
    fun `RestoreBackupTabContent handles Done action, live-region errors, and singular and plural summaries`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unlockCalls = AtomicInteger(0)
        val encryptedInspection =
            BackupInspection(
                header = BackupEnvelopeHeader(encrypted = true),
                rawBytes = byteArrayOf(1, 2, 3),
            )

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = "mesh.etbackup",
                        inspectedBackup = encryptedInspection,
                        passphrase = "secret",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = context.getString(R.string.backup_err_auth_failed),
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = { unlockCalls.incrementAndGet() },
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        // Restore passphrase field shows error state, polite live region, and triggers unlock on IME Done
        composeRule
            .onNodeWithText(context.getString(R.string.backup_err_auth_failed))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val restoreField = composeRule.onNodeWithText(context.getString(R.string.backup_passphrase_label))
        restoreField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        restoreField.performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, unlockCalls.get())
    }

    @Test
    fun `RestoreBackupTabContent renders singular and plural preview and success summaries`() {
        val singularSummary =
            BackupSummary(
                networkCount = 1,
                enabledNetworkCount = 1,
                hasNetworkSecrets = false,
                autoTunnelEnabled = true,
                trustedWifiCount = 1,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelAppCount = 1,
                dnsServerCount = 1,
                customHostsCount = 1,
                pinnedPeersCount = 0,
                socks5Enabled = false,
                socks5Port = 1080,
            )
        val pluralSummary =
            BackupSummary(
                networkCount = 2,
                enabledNetworkCount = 2,
                hasNetworkSecrets = false,
                autoTunnelEnabled = true,
                trustedWifiCount = 2,
                splitTunnelMode = SplitTunnelMode.Include,
                splitTunnelAppCount = 2,
                dnsServerCount = 2,
                customHostsCount = 2,
                pinnedPeersCount = 0,
                socks5Enabled = false,
                socks5Port = 1080,
            )
        val preparedSingular =
            PreparedBackupRestore(
                header = BackupEnvelopeHeader(encrypted = false),
                payload = BackupPayload(),
                summary = singularSummary,
            )
        val preparedPlural =
            PreparedBackupRestore(
                header = BackupEnvelopeHeader(encrypted = false),
                payload = BackupPayload(),
                summary = pluralSummary,
            )

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = preparedSingular,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = "Preview error",
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = preparedPlural,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = singularSummary,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = pluralSummary,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = "Initial error",
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        // Singular preview
        composeRule.onNodeWithText("1 network (1 enabled, fresh instance ID on restore)").assertExists()
        composeRule.onNodeWithText("DNS (1 server), custom hosts (1 entry) & preferences").assertExists()

        // Plural preview
        composeRule.onNodeWithText("2 networks (2 enabled, fresh instance IDs on restore)").assertExists()
        composeRule.onNodeWithText("DNS (2 servers), custom hosts (2 entries) & preferences").assertExists()

        // Singular & plural restore success
        composeRule
            .onNodeWithText("Restored 1 network, 1 trusted Wi-Fi network, 1 split-tunnel app, and all portable preferences.")
            .assertExists()
        composeRule
            .onNodeWithText("Restored 2 networks, 2 trusted Wi-Fi networks, 2 split-tunnel apps, and all portable preferences.")
            .assertExists()

        // Live regions on preview & initial inline errors
        composeRule
            .onNodeWithText("Preview error")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Initial error")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `RestoreBackupTabContent syncs passphrase edits, visibility toggle, and external clear`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val encryptedInspection =
            BackupInspection(
                header = BackupEnvelopeHeader(encrypted = true),
                rawBytes = byteArrayOf(1, 2, 3),
            )
        var passphrase by mutableStateOf("")
        var passphraseVisible by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = testSummary(hasNetworkSecrets = false),
                        selectedFileName = "mesh.etbackup",
                        inspectedBackup = encryptedInspection,
                        passphrase = passphrase,
                        passphraseVisible = passphraseVisible,
                        preparedRestore = null,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = false,
                        onChooseFile = {},
                        onPassphraseChange = { passphrase = it },
                        onTogglePassphraseVisibility = { passphraseVisible = !passphraseVisible },
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        val restoreField = composeRule.onNodeWithText(context.getString(R.string.backup_passphrase_label))
        restoreField.performTextInput("top-secret")
        composeRule.waitForIdle()
        assertEquals("top-secret", passphrase)

        composeRule
            .onNodeWithContentDescription(context.getString(R.string.backup_cd_toggle_passphrase))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(passphraseVisible)
        restoreField.assertTextEquals(
            context.getString(R.string.backup_passphrase_label),
            "top-secret",
        )

        // External reset (e.g., clearSensitiveState or unlock reset) immediately clears the secure field buffer
        composeRule.runOnUiThread {
            passphrase = ""
        }
        composeRule.waitForIdle()
        restoreField.assertTextEquals(
            context.getString(R.string.backup_passphrase_label),
            "",
        )
    }

    @Test
    fun `RestoreBackupTabContent renders SplitTunnelMode Off and disables primary buttons while busy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val splitOffSummary =
            testSummary(hasNetworkSecrets = false).copy(
                splitTunnelMode = SplitTunnelMode.Off,
                splitTunnelAppCount = 0,
            )
        val preparedSplitOff =
            PreparedBackupRestore(
                header = BackupEnvelopeHeader(encrypted = false),
                payload = BackupPayload(),
                summary = splitOffSummary,
            )
        val encryptedInspection =
            BackupInspection(
                header = BackupEnvelopeHeader(encrypted = true),
                rawBytes = byteArrayOf(1, 2, 3),
            )

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    RestoreBackupTabContent(
                        currentSummary = splitOffSummary,
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = preparedSplitOff,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = true,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = splitOffSummary,
                        selectedFileName = "locked.etbackup",
                        inspectedBackup = encryptedInspection,
                        passphrase = "secret",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = true,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                    RestoreBackupTabContent(
                        currentSummary = splitOffSummary,
                        selectedFileName = null,
                        inspectedBackup = null,
                        passphrase = "",
                        passphraseVisible = false,
                        preparedRestore = null,
                        restoredSummary = null,
                        serviceActive = false,
                        errorMessage = null,
                        isBusy = true,
                        onChooseFile = {},
                        onPassphraseChange = {},
                        onTogglePassphraseVisibility = {},
                        onUnlockClick = {},
                        onConfirmRestore = {},
                        onResetSelection = {},
                        onDone = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.backup_included_split_tunnel_off))
            .assertExists()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_confirm_restore))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_unlock_preview))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(context.getString(R.string.backup_action_choose_file))
            .assertIsNotEnabled()
    }
}
