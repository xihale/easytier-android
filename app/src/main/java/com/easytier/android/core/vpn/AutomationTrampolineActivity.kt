package com.easytier.android.core.vpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 外部自动化透明跳板 Activity（Android 12+ 可靠唤醒，适配 Samsung Modes and Routines / Tasker）。
 *
 * 默认禁用（android:enabled="false"）且受 `${applicationId}.permission.CONTROL_VPN` 保护。
 * 收到 Intent 后将执行派发给应用级协程，并立即 `finish()` 避免界面闪烁。
 */
class AutomationTrampolineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as? EasyTierApp
        val incomingIntent = intent
        if (app != null && AutomationAction.fromIntentAction(incomingIntent?.action) != null) {
            app.applicationScope.launch {
                withTimeoutOrNull(AUTOMATION_TIMEOUT_MS) {
                    app.container.automationIntentHandler.handleIntent(
                        intent = incomingIntent,
                        fromActivity = true,
                    )
                }
            }
        }
        finish()
    }

    companion object {
        private const val AUTOMATION_TIMEOUT_MS = 8_000L
    }
}
