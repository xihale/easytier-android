package com.easytier.android.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 外部自动化广播接收器：
 * 默认禁用（android:enabled="false"）且受 `${applicationId}.permission.CONTROL_VPN` 保护。
 * 遵循 [BootCompletedReceiver] 的 `goAsync()` + 8 秒超时模式，防止后台广播 ANR。
 */
class AutomationBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (AutomationAction.fromIntentAction(intent.action) == null) return
        val app = context.applicationContext as? EasyTierApp ?: return
        val pending = goAsync()
        app.applicationScope.launch {
            try {
                withTimeoutOrNull(AUTOMATION_TIMEOUT_MS) {
                    app.container.automationIntentHandler.handleIntent(
                        intent = intent,
                        fromActivity = false,
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val AUTOMATION_TIMEOUT_MS = 8_000L
    }
}
