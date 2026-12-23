package com.easytier.android.core.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SleepAlarmKind {
    Idle,
    ScheduleBoundary,
}

/**
 * 接收系统 [AlarmManager] 投递的无流量休眠与时段边界闹钟广播（非导出，仅限应用内部触发）。
 *
 * 仅在服务运行中时路由至 [VpnController.onSleepAlarmTriggered]，并通过 [goAsync] 在评估与
 * 休眠/唤醒切换完成前保持 CPU 活跃，避免在 Doze 期间半途挂起；服务已停止时直接忽略陈旧闹钟。
 */
class SleepAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        val kind =
            when (intent?.action) {
                ACTION_IDLE_SLEEP_ALARM -> SleepAlarmKind.Idle
                ACTION_SCHEDULE_BOUNDARY_ALARM -> SleepAlarmKind.ScheduleBoundary
                else -> return
            }
        val app = context.applicationContext as? EasyTierApp ?: return
        val controller = app.container.vpnController
        if (!controller.serviceRunning.value) return

        val pending = goAsync()
        app.applicationScope.launch {
            try {
                withTimeoutOrNull(ALARM_EVAL_TIMEOUT_MS) {
                    controller.onSleepAlarmTriggered(kind)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal const val ACTION_IDLE_SLEEP_ALARM = "com.easytier.android.action.IDLE_SLEEP_ALARM"
        internal const val ACTION_SCHEDULE_BOUNDARY_ALARM = "com.easytier.android.action.SCHEDULE_BOUNDARY_ALARM"
        internal const val REQUEST_CODE_IDLE_SLEEP = 4001
        internal const val REQUEST_CODE_SCHEDULE_BOUNDARY = 4002
        private const val ALARM_EVAL_TIMEOUT_MS = 8_000L
    }
}

/**
 * 基于 [AlarmManager.setAndAllowWhileIdle] 的 Doze 感知休眠闹钟调度器。
 *
 * - 空闲休眠倒计时使用 [AlarmManager.ELAPSED_REALTIME_WAKEUP]；
 * - 生效时段边界使用 [AlarmManager.RTC_WAKEUP]；
 * - minSdk = 24 全版本可用，无需 `SCHEDULE_EXACT_ALARM` 或 WakeLock 权限。
 */
internal class AndroidSleepAlarmScheduler(
    context: Context,
) : SleepAlarmScheduler {
    private val appContext = context.applicationContext

    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) {
        scheduleAlarm(
            alarmType = AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtMs = triggerAtElapsedMs,
            action = SleepAlarmReceiver.ACTION_IDLE_SLEEP_ALARM,
            requestCode = SleepAlarmReceiver.REQUEST_CODE_IDLE_SLEEP,
            label = "空闲休眠",
        )
    }

    override fun cancelIdleSleepAlarm() {
        cancelAlarm(
            action = SleepAlarmReceiver.ACTION_IDLE_SLEEP_ALARM,
            requestCode = SleepAlarmReceiver.REQUEST_CODE_IDLE_SLEEP,
            label = "空闲休眠",
        )
    }

    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) {
        scheduleAlarm(
            alarmType = AlarmManager.RTC_WAKEUP,
            triggerAtMs = triggerAtWallClockMs,
            action = SleepAlarmReceiver.ACTION_SCHEDULE_BOUNDARY_ALARM,
            requestCode = SleepAlarmReceiver.REQUEST_CODE_SCHEDULE_BOUNDARY,
            label = "休眠时段边界",
        )
    }

    override fun cancelBoundaryAlarm() {
        cancelAlarm(
            action = SleepAlarmReceiver.ACTION_SCHEDULE_BOUNDARY_ALARM,
            requestCode = SleepAlarmReceiver.REQUEST_CODE_SCHEDULE_BOUNDARY,
            label = "休眠时段边界",
        )
    }

    private fun scheduleAlarm(
        alarmType: Int,
        triggerAtMs: Long,
        action: String,
        requestCode: Int,
        label: String,
    ) {
        runCatching {
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            val pending =
                PendingIntent.getBroadcast(
                    appContext,
                    requestCode,
                    Intent(appContext, SleepAlarmReceiver::class.java).setAction(action),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            alarmManager.setAndAllowWhileIdle(alarmType, triggerAtMs, pending)
        }.onFailure { err ->
            Log.w(TAG, "调度${label}闹钟失败: ${err.message}")
        }
    }

    private fun cancelAlarm(
        action: String,
        requestCode: Int,
        label: String,
    ) {
        runCatching {
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            val pending =
                PendingIntent.getBroadcast(
                    appContext,
                    requestCode,
                    Intent(appContext, SleepAlarmReceiver::class.java).setAction(action),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
                ) ?: return
            alarmManager.cancel(pending)
            pending.cancel()
        }.onFailure { err ->
            Log.w(TAG, "取消${label}闹钟失败: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "AndroidSleepAlarmScheduler"
    }
}
