package com.easytier.android.ui.screens.settings

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import com.easytier.android.R
import com.easytier.android.core.backup.BackupArchiveCodec
import com.easytier.android.core.backup.BackupAuthFailedException
import com.easytier.android.core.backup.BackupInspection
import com.easytier.android.core.backup.BackupInvalidFormatException
import com.easytier.android.core.backup.BackupLimitExceededException
import com.easytier.android.core.backup.BackupSecurityException
import com.easytier.android.core.backup.BackupSummary
import com.easytier.android.core.backup.BackupVersionUnsupportedException
import com.easytier.android.core.backup.PreparedBackupRestore
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecureWindowEffect
import com.easytier.android.util.launchCreateDocumentSafely
import com.easytier.android.util.launchOpenDocumentSafely
import com.easytier.android.util.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class BackupSheetTab {
    Create,
    Restore,
}

@Composable
internal fun BackupRestoreSheet(
    currentSummary: BackupSummary,
    serviceActive: Boolean,
    hostLifecycleOwner: LifecycleOwner,
    onCreateBackupBytes: suspend (CharArray?) -> Result<ByteArray>,
    onInspectBackupUri: suspend (Uri) -> Result<BackupInspection>,
    onPrepareRestore: suspend (ByteArray, CharArray?) -> Result<PreparedBackupRestore>,
    onCommitRestore: suspend (PreparedBackupRestore) -> Result<BackupSummary>,
    onBackupSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val secretAuthenticator = LocalSecretAuthenticator.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var selectedTab by rememberSaveable { mutableStateOf(BackupSheetTab.Create) }

    // Create backup state
    var encryptWithPassword by rememberSaveable { mutableStateOf(true) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var passphraseVisible by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var pendingBackupBytes by remember { mutableStateOf<ByteArray?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var isAuthenticating by remember { mutableStateOf(false) }
    var exportUnlocked by remember { mutableStateOf(false) }

    // Restore backup state
    var selectedFileName by remember { mutableStateOf<String?>(null) }
    var inspectedBackup by remember { mutableStateOf<BackupInspection?>(null) }
    var restorePassphrase by remember { mutableStateOf("") }
    var restorePassphraseVisible by remember { mutableStateOf(false) }
    var preparedRestore by remember { mutableStateOf<PreparedBackupRestore?>(null) }
    var restoredSummary by remember { mutableStateOf<BackupSummary?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }

    fun clearSensitiveState() {
        passphrase = ""
        confirmPassphrase = ""
        restorePassphrase = ""
        pendingBackupBytes = null
        isAuthenticating = false
        exportUnlocked = false
    }

    DisposableEffect(Unit) {
        onDispose {
            clearSensitiveState()
        }
    }

    val saveDocumentLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { uri ->
            val bytes = pendingBackupBytes
            pendingBackupBytes = null
            if (uri == null || bytes == null) {
                isBusy = false
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                isBusy = true
                val writeResult =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val out =
                                context.contentResolver.openOutputStream(uri)
                                    ?: error("Unable to open output stream")
                            out.use { it.write(bytes) }
                        }
                    }
                isBusy = false
                writeResult
                    .onSuccess {
                        clearSensitiveState()
                        onBackupSaved()
                        onDismiss()
                    }.onFailure { err ->
                        haptics.reject()
                        createError =
                            resources.getString(
                                R.string.backup_err_save_failed,
                                err.message ?: err.javaClass.simpleName,
                            )
                    }
            }
        }

    val openDocumentLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                isBusy = true
                restoreError = null
                preparedRestore = null
                restoredSummary = null
                inspectedBackup = null
                restorePassphrase = ""
                selectedFileName = resolveDisplayName(context, uri)
                val inspectResult = onInspectBackupUri(uri)
                inspectResult
                    .onSuccess { inspection ->
                        if (!inspection.header.encrypted) {
                            val decodeResult = onPrepareRestore(inspection.rawBytes, null)
                            decodeResult
                                .onSuccess { prepared ->
                                    inspectedBackup = inspection
                                    preparedRestore = prepared
                                }.onFailure { err ->
                                    haptics.reject()
                                    restoreError = formatBackupError(resources, err)
                                }
                        } else {
                            inspectedBackup = inspection
                        }
                    }.onFailure { err ->
                        haptics.reject()
                        restoreError = formatBackupError(resources, err)
                    }
                isBusy = false
            }
        }

    val secureWindowActive =
        when (selectedTab) {
            BackupSheetTab.Create -> {
                encryptWithPassword || currentSummary.hasNetworkSecrets
            }

            BackupSheetTab.Restore -> {
                inspectedBackup?.header?.encrypted == true && preparedRestore == null
            }
        }

    AppModalBottomSheet(
        onDismissRequest = {
            if (!isBusy) {
                clearSensitiveState()
                onDismiss()
            }
        },
    ) {
        SecureWindowEffect(
            enabled = secureWindowActive,
            lifecycleOwner = hostLifecycleOwner,
            onStop = {
                passphraseVisible = false
                restorePassphraseVisible = false
                exportUnlocked = false
            },
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_sheet_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )

            Spacer(Modifier.height(16.dp))

            BackupModeSegmentedSelector(
                selectedTab = selectedTab,
                enabled = !isBusy,
                onSelect = { tab ->
                    selectedTab = tab
                    createError = null
                    restoreError = null
                },
            )

            Spacer(Modifier.height(16.dp))

            when (selectedTab) {
                BackupSheetTab.Create -> {
                    CreateBackupTabContent(
                        summary = currentSummary,
                        encryptWithPassword = encryptWithPassword,
                        passphrase = passphrase,
                        confirmPassphrase = confirmPassphrase,
                        passphraseVisible = passphraseVisible,
                        errorMessage = createError,
                        isBusy = isBusy,
                        onToggleEncrypt = { enabled ->
                            encryptWithPassword = enabled
                            createError = null
                        },
                        onPassphraseChange = {
                            passphrase = it
                            createError = null
                        },
                        onConfirmPassphraseChange = {
                            confirmPassphrase = it
                            createError = null
                        },
                        onTogglePassphraseVisibility = {
                            passphraseVisible = !passphraseVisible
                        },
                        onSaveClick = {
                            if (isBusy || isAuthenticating) return@CreateBackupTabContent
                            if (encryptWithPassword) {
                                if (passphrase.isEmpty()) {
                                    haptics.reject()
                                    createError = resources.getString(R.string.backup_err_passphrase_empty)
                                    return@CreateBackupTabContent
                                }
                                if (passphrase != confirmPassphrase) {
                                    haptics.reject()
                                    createError = resources.getString(R.string.backup_err_passphrase_mismatch)
                                    return@CreateBackupTabContent
                                }
                            }

                            fun launchBackupCreation() {
                                scope.launch {
                                    isBusy = true
                                    createError = null
                                    val chars = if (encryptWithPassword) passphrase.toCharArray() else null
                                    val buildResult = onCreateBackupBytes(chars)
                                    buildResult
                                        .onSuccess { bytes ->
                                            pendingBackupBytes = bytes
                                            launchCreateDocumentSafely(
                                                context = context,
                                                launcher = saveDocumentLauncher,
                                                mimeType = "application/octet-stream",
                                                suggestedFileName = BackupArchiveCodec.suggestedBackupFileName(),
                                                onUnavailable = {
                                                    pendingBackupBytes = null
                                                    isBusy = false
                                                    haptics.reject()
                                                    createError =
                                                        resources.getString(
                                                            R.string.backup_save_picker_unavailable_hint,
                                                        )
                                                },
                                            )
                                        }.onFailure { err ->
                                            isBusy = false
                                            haptics.reject()
                                            createError =
                                                resources.getString(
                                                    R.string.backup_err_save_failed,
                                                    err.message ?: err.javaClass.simpleName,
                                                )
                                        }
                                }
                            }
                            if (!currentSummary.hasNetworkSecrets || exportUnlocked) {
                                launchBackupCreation()
                            } else {
                                isAuthenticating = true
                                isBusy = true
                                createError = null
                                secretAuthenticator.authenticate(
                                    context = context,
                                    title = resources.getString(R.string.biometric_export_title),
                                    subtitle = resources.getString(R.string.biometric_export_subtitle),
                                    onAuthenticated = {
                                        isAuthenticating = false
                                        exportUnlocked = true
                                        launchBackupCreation()
                                    },
                                    onCancelledOrFailed = { failure ->
                                        isAuthenticating = false
                                        isBusy = false
                                        val message = failure.toUserMessage(resources)
                                        if (message != null) {
                                            haptics.reject()
                                            createError = message
                                        }
                                    },
                                )
                            }
                        },
                    )
                }

                BackupSheetTab.Restore -> {
                    RestoreBackupTabContent(
                        currentSummary = currentSummary,
                        selectedFileName = selectedFileName,
                        inspectedBackup = inspectedBackup,
                        passphrase = restorePassphrase,
                        passphraseVisible = restorePassphraseVisible,
                        preparedRestore = preparedRestore,
                        restoredSummary = restoredSummary,
                        serviceActive = serviceActive,
                        errorMessage = restoreError,
                        isBusy = isBusy,
                        onChooseFile = {
                            restoreError = null
                            launchOpenDocumentSafely(
                                context = context,
                                launcher = openDocumentLauncher,
                                mimeTypes = arrayOf("*/*"),
                                onUnavailable = {
                                    haptics.reject()
                                    restoreError =
                                        resources.getString(R.string.backup_open_picker_unavailable_hint)
                                },
                            )
                        },
                        onPassphraseChange = {
                            restorePassphrase = it
                            restoreError = null
                        },
                        onTogglePassphraseVisibility = {
                            restorePassphraseVisible = !restorePassphraseVisible
                        },
                        onUnlockClick = {
                            val inspection = inspectedBackup ?: return@RestoreBackupTabContent
                            if (restorePassphrase.isEmpty()) {
                                haptics.reject()
                                restoreError = resources.getString(R.string.backup_err_passphrase_empty)
                                return@RestoreBackupTabContent
                            }
                            scope.launch {
                                isBusy = true
                                restoreError = null
                                val chars = restorePassphrase.toCharArray()
                                val result = onPrepareRestore(inspection.rawBytes, chars)
                                result
                                    .onSuccess { prepared ->
                                        restorePassphrase = ""
                                        preparedRestore = prepared
                                    }.onFailure { err ->
                                        haptics.reject()
                                        restoreError = formatBackupError(resources, err)
                                    }
                                isBusy = false
                            }
                        },
                        onConfirmRestore = {
                            val prepared = preparedRestore ?: return@RestoreBackupTabContent
                            scope.launch {
                                isBusy = true
                                restoreError = null
                                val result = onCommitRestore(prepared)
                                result
                                    .onSuccess { summary ->
                                        preparedRestore = null
                                        inspectedBackup = null
                                        restoredSummary = summary
                                    }.onFailure { err ->
                                        haptics.reject()
                                        restoreError =
                                            resources.getString(
                                                R.string.backup_err_restore_failed,
                                                err.message ?: err.javaClass.simpleName,
                                            )
                                    }
                                isBusy = false
                            }
                        },
                        onResetSelection = {
                            selectedFileName = null
                            inspectedBackup = null
                            preparedRestore = null
                            restorePassphrase = ""
                            restoreError = null
                        },
                        onDone = {
                            clearSensitiveState()
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupModeSegmentedSelector(
    selectedTab: BackupSheetTab,
    enabled: Boolean,
    onSelect: (BackupSheetTab) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SegmentedPillTab(
                label = stringResource(R.string.backup_tab_create),
                selected = selectedTab == BackupSheetTab.Create,
                enabled = enabled,
                onClick = { onSelect(BackupSheetTab.Create) },
                modifier = Modifier.weight(1f),
            )
            SegmentedPillTab(
                label = stringResource(R.string.backup_tab_restore),
                selected = selectedTab == BackupSheetTab.Restore,
                enabled = enabled,
                onClick = { onSelect(BackupSheetTab.Restore) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SegmentedPillTab(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(CircleShape)
                .semantics { this.selected = selected }
                .clickable(enabled = enabled, role = Role.Tab, onClick = onClick),
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent,
        shadowElevation = if (selected) 1.dp else 0.dp,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp, horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style =
                    if (selected) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.labelLarge
                    },
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun rememberSyncedPassphraseState(
    value: String,
    onValueChange: (String) -> Unit,
): TextFieldState {
    val state = remember { TextFieldState(initialText = value) }
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    DisposableEffect(state) {
        onDispose {
            state.clearText()
        }
    }
    LaunchedEffect(value) {
        if (state.text.toString() != value) {
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != currentValue) {
                currentOnValueChange(text)
            }
        }
    }
    return state
}

@Composable
private fun CreateBackupTabContent(
    summary: BackupSummary,
    encryptWithPassword: Boolean,
    passphrase: String,
    confirmPassphrase: String,
    passphraseVisible: Boolean,
    errorMessage: String?,
    isBusy: Boolean,
    onToggleEncrypt: (Boolean) -> Unit,
    onPassphraseChange: (String) -> Unit,
    onConfirmPassphraseChange: (String) -> Unit,
    onTogglePassphraseVisibility: () -> Unit,
    onSaveClick: () -> Unit,
) {
    IncludedInBackupCard(
        summary = summary,
        encrypted = encryptWithPassword,
    )

    Spacer(Modifier.height(16.dp))

    SwitchRow(
        title = stringResource(R.string.backup_encrypt_title),
        subtitle = stringResource(R.string.backup_encrypt_subtitle),
        checked = encryptWithPassword,
        enabled = !isBusy,
        onCheckedChange = onToggleEncrypt,
    )

    Spacer(Modifier.height(12.dp))

    if (encryptWithPassword) {
        val passphraseState =
            rememberSyncedPassphraseState(
                value = passphrase,
                onValueChange = onPassphraseChange,
            )
        val confirmPassphraseState =
            rememberSyncedPassphraseState(
                value = confirmPassphrase,
                onValueChange = onConfirmPassphraseChange,
            )
        val textObfuscationMode =
            if (passphraseVisible) {
                TextObfuscationMode.Visible
            } else {
                TextObfuscationMode.Hidden
            }
        OutlinedSecureTextField(
            state = passphraseState,
            enabled = !isBusy,
            label = { Text(stringResource(R.string.backup_passphrase_label)) },
            textObfuscationMode = textObfuscationMode,
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                ),
            trailingIcon = {
                IconButton(onClick = onTogglePassphraseVisibility) {
                    Icon(
                        imageVector = if (passphraseVisible) AppIcons.VisibilityOff else AppIcons.Visibility,
                        contentDescription = stringResource(R.string.backup_cd_toggle_passphrase),
                    )
                }
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))

        OutlinedSecureTextField(
            state = confirmPassphraseState,
            enabled = !isBusy,
            isError = errorMessage != null,
            label = { Text(stringResource(R.string.backup_confirm_passphrase_label)) },
            textObfuscationMode = textObfuscationMode,
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
            onKeyboardAction = {
                if (!isBusy) onSaveClick()
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        UnencryptedWarningBanner(hasSecrets = summary.hasNetworkSecrets)
    }

    if (errorMessage != null) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    Spacer(Modifier.height(20.dp))

    Button(
        onClick = onSaveClick,
        enabled = !isBusy,
        shape = CircleShape,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp),
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(8.dp))
        } else {
            Icon(
                imageVector = if (encryptWithPassword) AppIcons.Lock else AppIcons.Save,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text =
                stringResource(
                    if (encryptWithPassword) {
                        R.string.backup_action_save_encrypted
                    } else {
                        R.string.backup_action_save_unencrypted
                    },
                ),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun IncludedInBackupCard(
    summary: BackupSummary,
    encrypted: Boolean,
) {
    val networksLine =
        when {
            summary.hasNetworkSecrets && encrypted -> {
                pluralStringResource(
                    R.plurals.backup_included_networks_protected,
                    summary.networkCount,
                    summary.networkCount,
                )
            }

            summary.hasNetworkSecrets -> {
                pluralStringResource(
                    R.plurals.backup_included_networks_unencrypted,
                    summary.networkCount,
                    summary.networkCount,
                )
            }

            else -> {
                pluralStringResource(
                    R.plurals.backup_included_networks_plain,
                    summary.networkCount,
                    summary.networkCount,
                )
            }
        }
    val splitLine =
        when (summary.splitTunnelMode) {
            SplitTunnelMode.Exclude -> {
                pluralStringResource(
                    R.plurals.backup_included_split_tunnel_exclude,
                    summary.splitTunnelAppCount,
                    summary.splitTunnelAppCount,
                )
            }

            SplitTunnelMode.Include -> {
                pluralStringResource(
                    R.plurals.backup_included_split_tunnel_include,
                    summary.splitTunnelAppCount,
                    summary.splitTunnelAppCount,
                )
            }

            SplitTunnelMode.Off -> {
                stringResource(R.string.backup_included_split_tunnel_off)
            }
        }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_included_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            ChecklistItem(networksLine)
            ChecklistItem(
                pluralStringResource(
                    R.plurals.backup_included_auto_tunnel,
                    summary.trustedWifiCount,
                    summary.trustedWifiCount,
                ),
            )
            ChecklistItem(splitLine)
            ChecklistItem(stringResource(R.string.backup_included_preferences))
        }
    }
}

@Composable
private fun ChecklistItem(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = AppIcons.CheckCircleOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun UnencryptedWarningBanner(hasSecrets: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text =
                    stringResource(
                        if (hasSecrets) {
                            R.string.backup_unencrypted_secret_warning
                        } else {
                            R.string.backup_unencrypted_general_warning
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
internal fun RestoreBackupTabContent(
    currentSummary: BackupSummary,
    selectedFileName: String?,
    inspectedBackup: BackupInspection?,
    passphrase: String,
    passphraseVisible: Boolean,
    preparedRestore: PreparedBackupRestore?,
    restoredSummary: BackupSummary?,
    serviceActive: Boolean,
    errorMessage: String?,
    isBusy: Boolean,
    onChooseFile: () -> Unit,
    onPassphraseChange: (String) -> Unit,
    onTogglePassphraseVisibility: () -> Unit,
    onUnlockClick: () -> Unit,
    onConfirmRestore: () -> Unit,
    onResetSelection: () -> Unit,
    onDone: () -> Unit,
) {
    when {
        restoredSummary != null -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = AppIcons.CheckCircleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = stringResource(R.string.backup_restore_success_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text =
                            stringResource(
                                R.string.backup_restore_success_detail,
                                pluralStringResource(
                                    R.plurals.backup_restore_success_networks_part,
                                    restoredSummary.networkCount,
                                    restoredSummary.networkCount,
                                ),
                                pluralStringResource(
                                    R.plurals.backup_restore_success_wifi_part,
                                    restoredSummary.trustedWifiCount,
                                    restoredSummary.trustedWifiCount,
                                ),
                                pluralStringResource(
                                    R.plurals.backup_restore_success_split_apps_part,
                                    restoredSummary.splitTunnelAppCount,
                                    restoredSummary.splitTunnelAppCount,
                                ),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onDone,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
            ) {
                Text(stringResource(R.string.common_close))
            }
        }

        preparedRestore != null -> {
            val summary = preparedRestore.summary
            RestoreOverwriteWarningCard(
                currentSummary = currentSummary,
                backupSummary = summary,
                hasUnresolvableAutoTunnelMappings = preparedRestore.payload.hasUnresolvableAutoTunnelMappings(),
            )

            Spacer(Modifier.height(12.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.backup_preview_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    ChecklistItem(
                        pluralStringResource(
                            R.plurals.backup_preview_networks,
                            summary.networkCount,
                            summary.networkCount,
                            summary.enabledNetworkCount,
                        ),
                    )
                    ChecklistItem(
                        pluralStringResource(
                            R.plurals.backup_included_auto_tunnel,
                            summary.trustedWifiCount,
                            summary.trustedWifiCount,
                        ),
                    )
                    val splitLine =
                        when (summary.splitTunnelMode) {
                            SplitTunnelMode.Exclude -> {
                                pluralStringResource(
                                    R.plurals.backup_included_split_tunnel_exclude,
                                    summary.splitTunnelAppCount,
                                    summary.splitTunnelAppCount,
                                )
                            }

                            SplitTunnelMode.Include -> {
                                pluralStringResource(
                                    R.plurals.backup_included_split_tunnel_include,
                                    summary.splitTunnelAppCount,
                                    summary.splitTunnelAppCount,
                                )
                            }

                            SplitTunnelMode.Off -> {
                                stringResource(R.string.backup_included_split_tunnel_off)
                            }
                        }
                    ChecklistItem(splitLine)
                    ChecklistItem(
                        stringResource(
                            R.string.backup_preview_dns_hosts,
                            pluralStringResource(
                                R.plurals.backup_preview_dns_servers_part,
                                summary.dnsServerCount,
                                summary.dnsServerCount,
                            ),
                            pluralStringResource(
                                R.plurals.backup_preview_custom_hosts_part,
                                summary.customHostsCount,
                                summary.customHostsCount,
                            ),
                        ),
                    )
                }
            }

            if (serviceActive) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.backup_restore_stop_service_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (errorMessage != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Spacer(Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onResetSelection,
                    enabled = !isBusy,
                    shape = CircleShape,
                    modifier = Modifier.heightIn(min = 50.dp),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = onConfirmRestore,
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.backup_action_confirm_restore))
                }
            }
        }

        inspectedBackup != null && inspectedBackup.header.encrypted -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.backup_selected_file_label,
                            selectedFileName ?: BackupArchiveCodec.FILE_EXTENSION,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onChooseFile,
                    enabled = !isBusy,
                ) {
                    Text(stringResource(R.string.backup_action_change_file))
                }
            }

            Spacer(Modifier.height(10.dp))

            val restorePassphraseState =
                rememberSyncedPassphraseState(
                    value = passphrase,
                    onValueChange = onPassphraseChange,
                )
            OutlinedSecureTextField(
                state = restorePassphraseState,
                enabled = !isBusy,
                isError = errorMessage != null,
                label = { Text(stringResource(R.string.backup_passphrase_label)) },
                textObfuscationMode =
                    if (passphraseVisible) {
                        TextObfuscationMode.Visible
                    } else {
                        TextObfuscationMode.Hidden
                    },
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                onKeyboardAction = {
                    if (!isBusy) onUnlockClick()
                },
                trailingIcon = {
                    IconButton(onClick = onTogglePassphraseVisibility) {
                        Icon(
                            imageVector = if (passphraseVisible) AppIcons.VisibilityOff else AppIcons.Visibility,
                            contentDescription = stringResource(R.string.backup_cd_toggle_passphrase),
                        )
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            if (errorMessage != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onUnlockClick,
                enabled = !isBusy,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(
                        imageVector = AppIcons.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.backup_action_unlock_preview))
            }
        }

        else -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Text(
                    text = stringResource(R.string.backup_restore_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }

            if (errorMessage != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onChooseFile,
                enabled = !isBusy,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(
                        imageVector = AppIcons.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.backup_action_choose_file))
            }
        }
    }
}

@Composable
private fun RestoreOverwriteWarningCard(
    currentSummary: BackupSummary,
    backupSummary: BackupSummary,
    hasUnresolvableAutoTunnelMappings: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.backup_restore_overwrite_warning_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Text(
                text = stringResource(R.string.backup_restore_overwrite_warning_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text =
                        stringResource(
                            R.string.backup_restore_compare_networks,
                            currentSummary.networkCount,
                            backupSummary.networkCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text =
                        stringResource(
                            R.string.backup_restore_compare_trusted_wifi,
                            currentSummary.trustedWifiCount,
                            backupSummary.trustedWifiCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text =
                        stringResource(
                            R.string.backup_restore_compare_split_tunnel,
                            currentSummary.splitTunnelAppCount,
                            backupSummary.splitTunnelAppCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (hasUnresolvableAutoTunnelMappings) {
                Text(
                    text = stringResource(R.string.backup_restore_legacy_mappings_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

internal fun formatBackupError(
    resources: Resources,
    err: Throwable,
): String =
    when (err) {
        is BackupAuthFailedException -> {
            resources.getString(R.string.backup_err_auth_failed)
        }

        is BackupVersionUnsupportedException -> {
            resources.getString(R.string.backup_err_unsupported_version, err.archiveVersion)
        }

        is BackupLimitExceededException -> {
            resources.getString(R.string.backup_err_limit_exceeded)
        }

        is BackupSecurityException -> {
            resources.getString(R.string.backup_err_security)
        }

        is BackupInvalidFormatException -> {
            resources.getString(R.string.backup_err_invalid_format)
        }

        else -> {
            resources.getString(R.string.backup_err_invalid_format)
        }
    }

internal suspend fun resolveDisplayName(
    context: Context,
    uri: Uri,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): String? =
    withContext(dispatcher) {
        try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                } ?: uri.lastPathSegment
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }
