package com.easytier.android.core.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.ui.components.VpnPermissionRecoveryDialog
import com.easytier.android.ui.components.VpnRecoveryMode
import com.easytier.android.ui.components.VpnResumeRecoveryAction
import com.easytier.android.ui.components.isAnotherVpnActive
import com.easytier.android.ui.components.openVpnSettings
import com.easytier.android.ui.components.resolveVpnRecoveryOnResume
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 仅限应用内部使用的透明跳板 Activity（android:exported="false"）。
 *
 * 磁贴点击与 VPN 建立失败通知无法直接弹出系统 VPN 授权框，统一由此跳板承接：
 * 1. 已获 VPN 授权时直接启动已勾选网络的服务并结束自身；
 * 2. 未获授权时拉起系统 VPN 授权框，用户同意后自动启动服务；
 * 3. 若授权被拒绝或取消，检测是否存在其他活跃 VPN 并展示统一的恢复弹窗，用户关闭或完成恢复后再 finish()。
 */
class VpnGrantTrampolineActivity : ComponentActivity() {
    private var recoveryMode by mutableStateOf<VpnRecoveryMode?>(null)
    private var awaitingSettingsReturn = false

    /** 授权框结果：通过则自动启动服务，拒绝/取消则展示冲突或重试恢复弹窗。 */
    private val vpnGrantLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            awaitingSettingsReturn = false
            if (result.resultCode == Activity.RESULT_OK) {
                recoveryMode = null
                startServiceAfterVpnGrant()
            } else {
                recoveryMode =
                    if (isAnotherVpnActive(this)) {
                        VpnRecoveryMode.Conflict
                    } else {
                        VpnRecoveryMode.Retry
                    }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.action == ACTION_SHORTCUT_DISCONNECT) {
            handleShortcutDisconnect()
            return
        }

        recoveryMode =
            savedInstanceState
                ?.getString(STATE_RECOVERY_MODE)
                ?.let { name -> runCatching { VpnRecoveryMode.valueOf(name) }.getOrNull() }
        awaitingSettingsReturn = savedInstanceState?.getBoolean(STATE_AWAITING_SETTINGS_RETURN, false) ?: false

        val themeMode =
            (application as? EasyTierApp)
                ?.container
                ?.settingsRepository
                ?.initialSettings()
                ?.themeMode
                ?: "system"

        setContent {
            val dark =
                when (themeMode) {
                    "light" -> false
                    "dark" -> true
                    else -> isSystemInDarkTheme()
                }
            EasyTierTheme(darkTheme = dark) {
                recoveryMode?.let { mode ->
                    VpnPermissionRecoveryDialog(
                        mode = mode,
                        onDismiss = {
                            awaitingSettingsReturn = false
                            recoveryMode = null
                            finish()
                        },
                        onRetry = {
                            awaitingSettingsReturn = false
                            recoveryMode = null
                            launchModeAwareStart()
                        },
                        onOpenVpnSettings = {
                            if (openVpnSettings(this@VpnGrantTrampolineActivity)) {
                                awaitingSettingsReturn = true
                            }
                        },
                        onUseProxyMode = {
                            awaitingSettingsReturn = false
                            recoveryMode = null
                            switchToProxyModeAndStart()
                        },
                    )
                }
            }
        }

        // 配置变更重建时等待既有 ActivityResult 回调或恢复既有弹窗，不重复拉起授权框
        if (savedInstanceState != null) return

        when (intent?.action) {
            ACTION_SHORTCUT_CONNECT -> handleShortcutConnect()
            else -> launchModeAwareStart()
        }
    }

    override fun onResume() {
        super.onResume()
        if (awaitingSettingsReturn && recoveryMode == VpnRecoveryMode.Conflict) {
            awaitingSettingsReturn = false
            when (val action = resolveVpnRecoveryOnResume(this)) {
                VpnResumeRecoveryAction.RunPendingAction -> {
                    recoveryMode = null
                    startServiceAfterVpnGrant()
                }

                is VpnResumeRecoveryAction.UpdateMode -> {
                    recoveryMode = action.mode
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        recoveryMode?.let { outState.putString(STATE_RECOVERY_MODE, it.name) }
        outState.putBoolean(STATE_AWAITING_SETTINGS_RETURN, awaitingSettingsReturn)
    }

    private fun isControllerActive(controller: VpnController): Boolean =
        controller.serviceRunning.value || controller.lifecycleState.value != ServiceLifecycleState.Stopped

    private fun blockLockedShortcut() {
        Log.d(TAG, "Shortcut action blocked by app lock quick-control guard")
        Toast
            .makeText(
                applicationContext,
                R.string.security_quick_control_locked_toast,
                Toast.LENGTH_SHORT,
            ).show()
        runCatching {
            startActivity(
                Intent(this@VpnGrantTrampolineActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }.onFailure { err ->
            Log.e(TAG, "拉起应用解锁失败", err)
        }
        finish()
    }

    private fun handleShortcutDisconnect() {
        lifecycleScope.launch {
            val container = (application as? EasyTierApp)?.container
            if (container != null) {
                val settings = container.settingsRepository.settings.first()
                if (container.appLockManager.shouldBlockQuickControl(settings)) {
                    blockLockedShortcut()
                    return@launch
                }
            }
            val existingController =
                if (container != null && container.isVpnControllerInitialized) {
                    container.vpnController
                } else {
                    null
                }
            if (existingController != null && isControllerActive(existingController)) {
                existingController.stopService()
                Toast
                    .makeText(
                        applicationContext,
                        R.string.shortcut_disconnecting,
                        Toast.LENGTH_SHORT,
                    ).show()
            } else {
                Toast
                    .makeText(
                        applicationContext,
                        R.string.shortcut_already_disconnected,
                        Toast.LENGTH_SHORT,
                    ).show()
            }
            finish()
        }
    }

    private fun handleShortcutConnect() {
        lifecycleScope.launch {
            val container = (application as? EasyTierApp)?.container
            if (container == null) {
                finish()
                return@launch
            }
            val settings = container.settingsRepository.settings.first()
            if (container.appLockManager.shouldBlockQuickControl(settings)) {
                blockLockedShortcut()
                return@launch
            }
            val existingController =
                if (container.isVpnControllerInitialized) {
                    container.vpnController
                } else {
                    null
                }
            if (existingController != null && isControllerActive(existingController)) {
                Toast
                    .makeText(
                        applicationContext,
                        R.string.shortcut_already_connected,
                        Toast.LENGTH_SHORT,
                    ).show()
                finish()
                return@launch
            }
            val enabled =
                container.networksRepository.networks
                    .first()
                    .filter { it.enabled }
            if (enabled.isEmpty()) {
                Toast.makeText(applicationContext, R.string.tile_no_network, Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this@VpnGrantTrampolineActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                )
                finish()
                return@launch
            }
            val controller = existingController ?: container.vpnController
            val preconditionError = controller.checkStartPreconditions(enabled)
            if (preconditionError != null) {
                Toast.makeText(applicationContext, preconditionError, Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            if (settings.enableVpn) {
                launchVpnPrepareOrStart()
            } else {
                startServiceInternal(container, preloadedTargets = enabled)
            }
        }
    }

    private fun launchModeAwareStart() {
        lifecycleScope.launch {
            val container = (application as? EasyTierApp)?.container
            if (container == null) {
                finish()
                return@launch
            }
            val vpnEnabled =
                container.settingsRepository.settings
                    .first()
                    .enableVpn
            if (vpnEnabled) {
                launchVpnPrepareOrStart()
            } else {
                startServiceInternal(container)
            }
        }
    }

    private fun launchVpnPrepareOrStart() {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            runCatching { vpnGrantLauncher.launch(prepare) }
                .onFailure { err ->
                    Log.e(TAG, "拉起系统 VPN 授权框失败", err)
                    recoveryMode =
                        if (isAnotherVpnActive(this)) {
                            VpnRecoveryMode.Conflict
                        } else {
                            VpnRecoveryMode.Retry
                        }
                }
        } else {
            startServiceAfterVpnGrant()
        }
    }

    private fun switchToProxyModeAndStart() {
        lifecycleScope.launch {
            val container = (application as? EasyTierApp)?.container
            if (container == null) {
                finish()
                return@launch
            }
            container.settingsRepository.disableVpnWithSocks5()
            Toast
                .makeText(
                    applicationContext,
                    R.string.vpn_recovery_proxy_mode_enabled,
                    Toast.LENGTH_SHORT,
                ).show()
            startServiceInternal(container)
        }
    }

    private fun startServiceAfterVpnGrant() {
        lifecycleScope.launch {
            val container = (application as? EasyTierApp)?.container
            if (container == null) {
                finish()
                return@launch
            }
            startServiceInternal(container)
        }
    }

    private suspend fun startServiceInternal(
        container: com.easytier.android.AppContainer,
        preloadedTargets: List<com.easytier.android.data.model.SavedNetwork>? = null,
    ) {
        try {
            val targets =
                preloadedTargets
                    ?: run {
                        val allNetworks = container.networksRepository.networks.first()
                        val targetName = intent?.getStringExtra(EXTRA_TARGET_NETWORK_NAME)
                        if (targetName != null) {
                            val matched = AutomationIntentHandler.validateTargetNetwork(targetName, allNetworks)
                            if (matched == null) return
                            listOf(matched)
                        } else {
                            allNetworks.filter { it.enabled }
                        }
                    }
            container.vpnController
                .startService(targets)
                .onSuccess {
                    if (intent?.action == ACTION_SHORTCUT_CONNECT) {
                        Toast
                            .makeText(
                                applicationContext,
                                R.string.shortcut_connecting,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                }.onFailure { err ->
                    Toast
                        .makeText(
                            applicationContext,
                            err.message ?: getString(R.string.editor_err_start_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                    if (intent?.getBooleanExtra(EXTRA_OPEN_LOGS_ON_FAILURE, false) == true) {
                        runCatching {
                            startActivity(MainActivity.createDiagnosticLogsIntent(this@VpnGrantTrampolineActivity))
                        }.onFailure { launchErr ->
                            Log.e(TAG, "打开诊断日志页面失败", launchErr)
                        }
                    }
                }
        } finally {
            finish()
        }
    }

    companion object {
        private const val TAG = "VpnGrantTrampoline"
        private const val STATE_RECOVERY_MODE = "recovery_mode"
        private const val STATE_AWAITING_SETTINGS_RETURN = "awaiting_settings_return"
        private const val EXTRA_TARGET_NETWORK_NAME = "com.easytier.android.internal.TARGET_NETWORK_NAME"
        internal const val EXTRA_OPEN_LOGS_ON_FAILURE = "com.easytier.android.internal.OPEN_LOGS_ON_FAILURE"
        internal const val ACTION_SHORTCUT_CONNECT = "com.easytier.android.internal.SHORTCUT_CONNECT"
        internal const val ACTION_SHORTCUT_DISCONNECT = "com.easytier.android.internal.SHORTCUT_DISCONNECT"

        fun createIntent(
            context: Context,
            targetNetworkName: String? = null,
            openLogsOnFailure: Boolean = false,
        ): Intent =
            Intent(context, VpnGrantTrampolineActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply {
                    if (targetNetworkName != null) {
                        putExtra(EXTRA_TARGET_NETWORK_NAME, targetNetworkName)
                    }
                    if (openLogsOnFailure) {
                        putExtra(EXTRA_OPEN_LOGS_ON_FAILURE, true)
                    }
                }
    }
}
