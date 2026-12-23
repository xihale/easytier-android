package com.easytier.android.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.easytier.android.data.store.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 返回一个启动函数：VPN 未授权时先弹系统授权框，授权通过后自动继续执行 [block]，
 * 拒绝或取消时重置 pending 并回调 [onDenied]；已授权则直接执行。
 * 用于「开启服务（TUN）」等入口，避免 TUN 建立因未授权静默失败或状态卡死。
 *
 * pending 用 rememberSaveable：授权框遮挡期间 Activity 可能被回收重建，
 * 普通 remember 会丢失状态导致授权成功后回调变空操作。
 */
@Composable
fun rememberWithVpnPermission(
    enabled: Boolean = true,
    onDenied: () -> Unit = {},
    block: () -> Unit,
): () -> Unit {
    val context: Context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf(false) }
    val currentBlock by rememberUpdatedState(block)
    val currentOnDenied by rememberUpdatedState(onDenied)
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val wasPending = pending
            pending = false
            if (!wasPending) return@rememberLauncherForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                currentBlock()
            } else {
                currentOnDenied()
            }
        }
    return {
        when {
            // 仅引擎模式：不建 TUN，无需 VPN 权限
            !enabled -> {
                currentBlock()
            }

            else -> {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    pending = true
                    launcher.launch(prepareIntent)
                } else {
                    currentBlock()
                }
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
                    runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                } else {
                    promptedThisSession = true
                }
            }
        }
    }
}
