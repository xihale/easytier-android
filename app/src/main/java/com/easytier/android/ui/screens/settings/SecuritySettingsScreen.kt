package com.easytier.android.ui.screens.settings

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.data.store.AppLockTimeout
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.SettingRow
import com.easytier.android.ui.components.SettingsSectionLabel
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.BiometricSecretGuard
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.toUserMessage
import kotlinx.coroutines.launch

private val APP_LOCK_TIMEOUT_OPTIONS =
    listOf(
        AppLockTimeout.IMMEDIATE_SEC.toString() to R.string.security_auto_lock_option_immediate,
        AppLockTimeout.THIRTY_SEC.toString() to R.string.security_auto_lock_option_30s,
        AppLockTimeout.DEFAULT_SEC.toString() to R.string.security_auto_lock_option_60s,
        AppLockTimeout.FIVE_MIN_SEC.toString() to R.string.security_auto_lock_option_5m,
    )

@StringRes
internal fun appLockTimeoutSubtitleRes(seconds: Int): Int =
    when (AppLockTimeout.sanitize(seconds)) {
        AppLockTimeout.IMMEDIATE_SEC -> R.string.security_auto_lock_immediate
        AppLockTimeout.THIRTY_SEC -> R.string.security_auto_lock_30s
        AppLockTimeout.FIVE_MIN_SEC -> R.string.security_auto_lock_5m
        else -> R.string.security_auto_lock_60s
    }

/** 安全与隐私设置页：配置生物识别应用锁、后台宽限时长、快捷控制锁定与全局防截屏保护。 */
@Composable
fun SecuritySettingsScreen(
    onBack: () -> Unit,
    vm: SettingsViewModel = viewModel(),
) {
    val s by vm.settings.collectAsStateWithLifecycle()

    SecuritySettingsContent(
        appLockEnabled = s.appLockEnabled,
        appLockTimeoutSec = s.appLockTimeoutSec,
        lockQuickControls = s.lockQuickControls,
        screenProtectionEnabled = s.screenProtectionEnabled,
        onAppLockEnabledChange = vm::setAppLockEnabled,
        onAppLockTimeoutSecChange = vm::setAppLockTimeoutSec,
        onLockQuickControlsChange = vm::setLockQuickControls,
        onScreenProtectionEnabledChange = vm::setScreenProtectionEnabled,
        onBack = onBack,
    )
}

@Composable
internal fun SecuritySettingsContent(
    appLockEnabled: Boolean,
    appLockTimeoutSec: Int,
    lockQuickControls: Boolean,
    screenProtectionEnabled: Boolean,
    onAppLockEnabledChange: (Boolean) -> Unit,
    onAppLockTimeoutSecChange: (Int) -> Unit,
    onLockQuickControlsChange: (Boolean) -> Unit,
    onScreenProtectionEnabledChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    isDeviceSecureProvider: (Context) -> Boolean = BiometricSecretGuard::isDeviceSecure,
    openSecuritySettings: ((Context) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val authenticator = LocalSecretAuthenticator.current
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var deviceSecure by remember { mutableStateOf(isDeviceSecureProvider(context)) }
    var showTimeoutDialog by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context, isDeviceSecureProvider) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    deviceSecure = isDeviceSecureProvider(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val authEnableTitle = stringResource(R.string.security_auth_enable_title)
    val authEnableSubtitle = stringResource(R.string.security_auth_enable_subtitle)
    val authDisableTitle = stringResource(R.string.security_auth_disable_title)
    val authDisableSubtitle = stringResource(R.string.security_auth_disable_subtitle)

    fun launchDeviceLockSettings() {
        val opened =
            openSecuritySettings?.invoke(context)
                ?: run {
                    val primary = Intent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD)
                    val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS)
                    runCatching { context.startActivity(primary) }.isSuccess ||
                        runCatching { context.startActivity(fallback) }.isSuccess
                }
        if (!opened) {
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(
                    message = resources.getString(R.string.security_device_lock_open_settings_failed),
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    fun handleAuthFailure(failure: SecretAuthFailure) {
        val message = failure.toUserMessage(resources) ?: return
        haptics.reject()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val actionLabel =
                if (failure == SecretAuthFailure.AuthenticatorUnavailable) {
                    resources.getString(R.string.security_device_lock_required_action)
                } else {
                    null
                }
            val result =
                snackbar.showSnackbar(
                    message = message,
                    actionLabel = actionLabel,
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) {
                launchDeviceLockSettings()
            }
        }
    }

    fun handleAppLockToggle(wantEnabled: Boolean) {
        val currentlySecure = isDeviceSecureProvider(context)
        deviceSecure = currentlySecure
        if (wantEnabled) {
            if (!currentlySecure) {
                haptics.reject()
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result =
                        snackbar.showSnackbar(
                            message = resources.getString(R.string.security_device_lock_required_message),
                            actionLabel = resources.getString(R.string.security_device_lock_required_action),
                            duration = SnackbarDuration.Long,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        launchDeviceLockSettings()
                    }
                }
                return
            }
            authenticator.authenticate(
                context = context,
                title = authEnableTitle,
                subtitle = authEnableSubtitle,
                onAuthenticated = { onAppLockEnabledChange(true) },
                onCancelledOrFailed = ::handleAuthFailure,
            )
        } else {
            if (!currentlySecure) {
                onAppLockEnabledChange(false)
                return
            }
            authenticator.authenticate(
                context = context,
                title = authDisableTitle,
                subtitle = authDisableSubtitle,
                onAuthenticated = { onAppLockEnabledChange(false) },
                onCancelledOrFailed = ::handleAuthFailure,
            )
        }
    }

    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val primaryTint = MaterialTheme.colorScheme.primary
    val secondaryDisabledAlpha = if (appLockEnabled) 1f else 0.5f

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.settings_security),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))

            SettingsSectionLabel(stringResource(R.string.security_section_app_lock))
            GroupedSection(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                SwitchRow(
                    title = stringResource(R.string.security_app_lock_title),
                    subtitle =
                        if (!deviceSecure && !appLockEnabled) {
                            stringResource(R.string.security_device_lock_required_title)
                        } else {
                            stringResource(R.string.security_app_lock_subtitle)
                        },
                    icon = AppIcons.Lock,
                    iconTint = primaryTint,
                    checked = appLockEnabled,
                    onCheckedChange = ::handleAppLockToggle,
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 52.dp),
                    color = dividerColor,
                )
                SettingRow(
                    title = stringResource(R.string.security_auto_lock_title),
                    subtitle = stringResource(appLockTimeoutSubtitleRes(appLockTimeoutSec)),
                    icon = AppIcons.Timer,
                    iconTint = primaryTint,
                    modifier = Modifier.alpha(secondaryDisabledAlpha),
                    onClick = if (appLockEnabled) ({ showTimeoutDialog = true }) else null,
                    trailing = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 52.dp),
                    color = dividerColor,
                )
                SwitchRow(
                    title = stringResource(R.string.security_lock_quick_controls_title),
                    subtitle = stringResource(R.string.security_lock_quick_controls_subtitle),
                    icon = AppIcons.Tune,
                    iconTint = primaryTint,
                    checked = lockQuickControls,
                    enabled = appLockEnabled,
                    modifier = Modifier.alpha(secondaryDisabledAlpha),
                    onCheckedChange = onLockQuickControlsChange,
                )
            }

            Spacer(Modifier.height(20.dp))

            SettingsSectionLabel(stringResource(R.string.security_section_screen_privacy))
            GroupedSection(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                SwitchRow(
                    title = stringResource(R.string.security_screen_protection_title),
                    subtitle = stringResource(R.string.security_screen_protection_subtitle),
                    icon = AppIcons.VisibilityOff,
                    iconTint = primaryTint,
                    checked = screenProtectionEnabled,
                    onCheckedChange = onScreenProtectionEnabledChange,
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.security_footer_note),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        lineHeight = 19.sp,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showTimeoutDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.security_auto_lock_dialog_title),
            options = APP_LOCK_TIMEOUT_OPTIONS,
            selected = AppLockTimeout.sanitize(appLockTimeoutSec).toString(),
            onSelect = { raw ->
                raw.toIntOrNull()?.let(onAppLockTimeoutSecChange)
                showTimeoutDialog = false
            },
            onDismiss = { showTimeoutDialog = false },
        )
    }
}
