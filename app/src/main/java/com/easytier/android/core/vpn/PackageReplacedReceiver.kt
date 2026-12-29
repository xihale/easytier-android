package com.easytier.android.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.easytier.android.EasyTierApp
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 应用覆盖安装/更新后恢复此前运行中的服务。
 * 遵循 [BootCompletedReceiver] 的 `goAsync()` + 8 秒超时模式，防止后台广播 ANR。
 */
class PackageReplacedReceiver internal constructor(
    private val readSettings: suspend (EasyTierApp) -> AppSettings,
    private val startAutoTunnel: (Context) -> Unit,
    private val recoverVpn: suspend (EasyTierApp) -> PackageReplaceRecoveryOutcome,
) : BroadcastReceiver() {
    constructor() : this(
        readSettings = { app ->
            app.container.settingsRepository.settings
                .first()
        },
        startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
        recoverVpn = { app -> app.container.vpnController.recoverFromPackageReplaced() },
    )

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
                    val settings = readSettings(app)
                    if (settings.autoTunnelEnabled) {
                        startAutoTunnel(app)
                    }
                    if (!settings.serviceDesiredRunning) return@withTimeoutOrNull
                    recoverVpn(app)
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
