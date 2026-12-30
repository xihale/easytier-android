package com.easytier.android.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easytier.android.R
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.isTelevisionDevice
import com.easytier.android.util.runIgnoringExceptions
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** VPN 权限被拒后的恢复弹窗模式：冲突模式（检测到其他活跃 VPN）或重试模式（无其他 VPN）。 */
enum class VpnRecoveryMode {
    Conflict,
    Retry,
}

/** 从系统 VPN 设置返回（ON_RESUME）时对冲突恢复弹窗的计算结果。 */
internal sealed interface VpnResumeRecoveryAction {
    data object RunPendingAction : VpnResumeRecoveryAction

    data class UpdateMode(
        val mode: VpnRecoveryMode,
    ) : VpnResumeRecoveryAction
}

/**
 * 从系统 VPN 设置返回后重新评估 VPN 授权与冲突状态：
 * - 若已不再需要 VPN 权限或系统 VPN 权限已授予，直接执行待继续操作；
 * - 否则重新检查 [isAnotherVpnActive]，无活跃冲突 VPN 时降级为 [VpnRecoveryMode.Retry]。
 */
internal fun resolveVpnRecoveryOnResume(
    context: Context,
    vpnEnabled: Boolean = true,
): VpnResumeRecoveryAction {
    if (!vpnEnabled || VpnService.prepare(context) == null) {
        return VpnResumeRecoveryAction.RunPendingAction
    }
    val nextMode =
        if (isAnotherVpnActive(context)) {
            VpnRecoveryMode.Conflict
        } else {
            VpnRecoveryMode.Retry
        }
    return VpnResumeRecoveryAction.UpdateMode(nextMode)
}

/**
 * 检测系统当前是否已有其他 VPN 处于活跃状态。
 * 仅依赖已声明的 ACCESS_NETWORK_STATE 权限检查活动网络的 TRANSPORT_VPN 能力，
 * 不枚举其他已安装应用包名。
 */
fun isAnotherVpnActive(context: Context): Boolean =
    runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }.getOrDefault(false)

/**
 * 打开 Android 系统 VPN 设置页；若定制 ROM 缺少该设置页，安全降级为 Toast 提示而不崩溃。
 */
fun openVpnSettings(context: Context): Boolean {
    val intent =
        Intent(Settings.ACTION_VPN_SETTINGS).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    return runCatching {
        context.startActivity(intent)
        true
    }.getOrElse {
        Toast
            .makeText(
                context.applicationContext,
                R.string.vpn_recovery_open_settings_failed,
                Toast.LENGTH_LONG,
            ).show()
        false
    }
}

/**
 * 统一的 VPN 权限恢复弹窗（Calm Instrument 风格）：
 * - [VpnRecoveryMode.Conflict]：提示 Android 单 VPN 限制，提供打开系统 VPN 设置、
 *   切换代理 / Clash 模式（可选）以及重试授权操作；
 * - [VpnRecoveryMode.Retry]：说明 TUN 虚拟网卡为何需要 VPN 权限，提供一键重试授权。
 */
@Composable
fun VpnPermissionRecoveryDialog(
    mode: VpnRecoveryMode,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onUseProxyMode: (() -> Unit)? = null,
) {
    val statusColors = LocalStatusColors.current
    val context = LocalContext.current
    val inputModeManager = LocalInputModeManager.current
    val primaryFocusRequester = remember { FocusRequester() }
    val isConflict = mode == VpnRecoveryMode.Conflict

    LaunchedEffect(mode) {
        if (inputModeManager.inputMode != InputMode.Touch || isTelevisionDevice(context)) {
            try {
                primaryFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 400.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = 0.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(
                                if (isConflict) {
                                    statusColors.warningContainer
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isConflict) AppIcons.GppMaybe else AppIcons.Shield,
                        contentDescription = null,
                        tint =
                            if (isConflict) {
                                statusColors.warning
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        modifier = Modifier.size(24.dp),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text =
                            stringResource(
                                if (isConflict) {
                                    R.string.vpn_recovery_conflict_title
                                } else {
                                    R.string.vpn_recovery_retry_title
                                },
                            ),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                if (isConflict) {
                                    R.string.vpn_recovery_conflict_body
                                } else {
                                    R.string.vpn_recovery_retry_body
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (isConflict && onUseProxyMode != null) {
                    Surface(
                        onClick = onUseProxyMode,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .dpadFocusRing(shape = MaterialTheme.shapes.medium),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 0.dp,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                modifier = Modifier.size(36.dp),
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                tonalElevation = 0.dp,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = AppIcons.Tune,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.vpn_recovery_proxy_mode_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.vpn_recovery_proxy_mode_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                Button(
                    onClick = if (isConflict) onOpenVpnSettings else onRetry,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(primaryFocusRequester)
                            .dpadFocusRing(shape = MaterialTheme.shapes.medium)
                            .testTag("vpn_recovery_primary_button"),
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isConflict) {
                                    R.string.vpn_recovery_open_settings
                                } else {
                                    R.string.vpn_recovery_try_again
                                },
                            ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (isConflict) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.dpadFocusRing(shape = MaterialTheme.shapes.medium),
                        ) {
                            Text(
                                text = stringResource(R.string.common_cancel),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = onRetry,
                            modifier = Modifier.dpadFocusRing(shape = MaterialTheme.shapes.medium),
                        ) {
                            Text(
                                text = stringResource(R.string.vpn_recovery_try_again),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.dpadFocusRing(shape = MaterialTheme.shapes.medium),
                        ) {
                            Text(
                                text = stringResource(R.string.common_cancel),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 返回一个启动函数：VPN 未授权时先弹系统授权框，授权通过后自动继续执行 [block]，
 * 拒绝或取消时检测是否存在其他活跃 VPN 并展示统一的 [VpnPermissionRecoveryDialog]，
 * 同时重置 pending 并回调 [onDenied]；已授权则直接执行。
 * 用于「开启服务（TUN）」等入口，避免 TUN 建立因未授权静默失败或状态卡死。
 *
 * pending 与 recoveryMode 均用 rememberSaveable：授权框或恢复弹窗遮挡期间 Activity 可能被回收重建，
 * 普通 remember 会丢失状态导致授权结果或恢复引导丢失。
 */
@Composable
fun rememberWithVpnPermission(
    enabled: Boolean = true,
    onDenied: () -> Unit = {},
    onUseProxyMode: (() -> Unit)? = null,
    block: () -> Unit,
): () -> Unit {
    val context: Context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var pending by rememberSaveable { mutableStateOf(false) }
    var recoveryMode by rememberSaveable { mutableStateOf<VpnRecoveryMode?>(null) }
    var awaitingSettingsReturn by rememberSaveable { mutableStateOf(false) }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentBlock by rememberUpdatedState(block)
    val currentOnDenied by rememberUpdatedState(onDenied)
    val currentOnUseProxyMode by rememberUpdatedState(onUseProxyMode)
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val wasPending = pending
            pending = false
            awaitingSettingsReturn = false
            if (!wasPending) return@rememberLauncherForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                recoveryMode = null
                currentBlock()
            } else {
                recoveryMode =
                    if (isAnotherVpnActive(context)) {
                        VpnRecoveryMode.Conflict
                    } else {
                        VpnRecoveryMode.Retry
                    }
                currentOnDenied()
            }
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME &&
                    awaitingSettingsReturn &&
                    recoveryMode == VpnRecoveryMode.Conflict
                ) {
                    awaitingSettingsReturn = false
                    when (val action = resolveVpnRecoveryOnResume(context, vpnEnabled = currentEnabled)) {
                        VpnResumeRecoveryAction.RunPendingAction -> {
                            recoveryMode = null
                            currentBlock()
                        }

                        is VpnResumeRecoveryAction.UpdateMode -> {
                            recoveryMode = action.mode
                        }
                    }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestOrRun() {
        awaitingSettingsReturn = false
        when {
            // 仅引擎模式：不建 TUN，无需 VPN 权限
            !enabled -> {
                currentBlock()
            }

            else -> {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    pending = true
                    runCatching { launcher.launch(prepareIntent) }
                        .onFailure {
                            pending = false
                            recoveryMode =
                                if (isAnotherVpnActive(context)) {
                                    VpnRecoveryMode.Conflict
                                } else {
                                    VpnRecoveryMode.Retry
                                }
                            currentOnDenied()
                        }
                } else {
                    recoveryMode = null
                    currentBlock()
                }
            }
        }
    }

    recoveryMode?.let { mode ->
        VpnPermissionRecoveryDialog(
            mode = mode,
            onDismiss = {
                awaitingSettingsReturn = false
                recoveryMode = null
            },
            onRetry = {
                awaitingSettingsReturn = false
                recoveryMode = null
                requestOrRun()
            },
            onOpenVpnSettings = {
                if (openVpnSettings(context)) {
                    awaitingSettingsReturn = true
                }
            },
            onUseProxyMode =
                if (onUseProxyMode != null) {
                    {
                        awaitingSettingsReturn = false
                        recoveryMode = null
                        currentOnUseProxyMode?.invoke()
                    }
                } else {
                    null
                },
        )
    }

    return ::requestOrRun
}

/**
 * 返回切换到代理 / Clash 模式成功后的统一反馈回调：
 * 先执行可选的 [beforeFeedback]（如请求通知权限），
 * 若提供了 [onOpenClashHelp] 则以 applicationContext 弹出短 Toast 并跳转 Clash 帮助页，
 * 否则通过 [onShowSnackbar] 在当前页面展示提示。
 */
@Composable
fun rememberProxyModeEnabledFeedback(
    onOpenClashHelp: (() -> Unit)?,
    onShowSnackbar: (String) -> Unit,
    beforeFeedback: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val message = stringResource(R.string.vpn_recovery_proxy_mode_enabled)
    val currentBeforeFeedback by rememberUpdatedState(beforeFeedback)
    val currentOnOpenClashHelp by rememberUpdatedState(onOpenClashHelp)
    val currentOnShowSnackbar by rememberUpdatedState(onShowSnackbar)
    return remember(context, message) {
        {
            currentBeforeFeedback()
            val openClashHelp = currentOnOpenClashHelp
            if (openClashHelp != null) {
                Toast
                    .makeText(
                        context.applicationContext,
                        message,
                        Toast.LENGTH_SHORT,
                    ).show()
                openClashHelp()
            } else {
                currentOnShowSnackbar(message)
            }
        }
    }
}

internal fun shouldPromptNotificationPermission(
    sdkInt: Int,
    alreadyGranted: Boolean,
    alreadyPrompted: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !alreadyGranted && !alreadyPrompted

/**
 * 首次启动服务时在 Android 13+ 请求通知权限（最多一次）。
 * 无论用户允许或拒绝，都不阻塞服务启动；已请求标记持久化到设置中，避免后续冷启动重复打扰。
 */
@Composable
fun rememberFirstStartNotificationRequester(settingsRepository: SettingsRepository): () -> Unit {
    val context: Context = LocalContext.current
    val scope = rememberCoroutineScope()
    var promptedThisSession by rememberSaveable { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { /* 不阻塞服务运行，拒绝后也不再重复弹窗 */ }

    return {
        val alreadyGranted =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
        if (shouldPromptNotificationPermission(Build.VERSION.SDK_INT, alreadyGranted, promptedThisSession)) {
            scope.launch {
                val persistedPrompted = settingsRepository.settings.first().notificationPermissionPrompted
                if (shouldPromptNotificationPermission(Build.VERSION.SDK_INT, alreadyGranted, persistedPrompted)) {
                    promptedThisSession = true
                    settingsRepository.setNotificationPermissionPrompted(true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runIgnoringExceptions { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                    }
                } else {
                    promptedThisSession = true
                }
            }
        }
    }
}
