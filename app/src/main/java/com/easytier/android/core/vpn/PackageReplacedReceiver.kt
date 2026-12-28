package com.easytier.android.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 应用覆盖安装/更新后恢复此前运行中的服务。
 * 遵循 [BootCompletedReceiver] 的 `goAsync()` + 8 秒超时模式，防止后台广播 ANR。
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as? EasyTierApp ?: return
        val pending = goAsync()
        app.applicationScope.launch {
            try {
                withTimeoutOrNull(PACKAGE_REPLACED_TIMEOUT_MS) {
                    val settings =
                        app.container.settingsRepository.settings
                            .first()
                    if (!settings.serviceDesiredRunning) return@withTimeoutOrNull
                    app.container.vpnController.recoverFromPackageReplaced()
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val PACKAGE_REPLACED_TIMEOUT_MS = 8_000L
    }
}
