package com.easytier.android.core.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.util.BackgroundPermission

/**
 * 统一的 VPN 后台告警通知发送与权限提醒去重工具。
 *
 * 复用 `easytier_vpn_alert` 通知渠道与 [VpnGrantTrampolineActivity] 内部跳板，
 * 并在 Android 13+ 缺少 `POST_NOTIFICATIONS` 权限时安全降级为告警日志而不抛出异常。
 */
internal object VpnAlertNotifications {
    private const val TAG = "VpnAlertNotifications"
    const val CHANNEL_ALERT_ID = "easytier_vpn_alert"
    const val FAILURE_NOTIFICATION_ID = 2
    const val PERMISSION_NOTIFICATION_ID = 3
    private const val FAILURE_PENDING_INTENT_REQUEST_CODE = 2
    private const val PERMISSION_PENDING_INTENT_REQUEST_CODE = 3
    private const val FAILURE_LOGS_ACTION_REQUEST_CODE = 4
    internal const val PERMISSION_ALERT_DEDUP_WINDOW_MS = 30_000L

    private val dedupLock = Any()
    private var lastPermissionAlertElapsedMs: Long = Long.MIN_VALUE

    internal fun tryAcquirePermissionAlertSlot(nowElapsedMs: Long = currentElapsedRealtimeMs()): Boolean =
        synchronized(dedupLock) {
            val prev = lastPermissionAlertElapsedMs
            if (prev != Long.MIN_VALUE && nowElapsedMs - prev in 0 until PERMISSION_ALERT_DEDUP_WINDOW_MS) {
                false
            } else {
                lastPermissionAlertElapsedMs = nowElapsedMs
                true
            }
        }

    internal fun resetPermissionAlertDeduplication() {
        synchronized(dedupLock) {
            lastPermissionAlertElapsedMs = Long.MIN_VALUE
        }
    }

    fun postPermissionAlert(
        context: Context,
        title: String,
        message: String,
        nowElapsedMs: Long = currentElapsedRealtimeMs(),
        onLogWarn: (String) -> Unit = { Log.w(TAG, it) },
    ): Boolean {
        if (!BackgroundPermission.areNotificationsEnabled(context)) {
            onLogWarn("无法发送 VPN 授权告警通知：通知权限未授予或系统通知已关闭")
            return false
        }
        if (!tryAcquirePermissionAlertSlot(nowElapsedMs)) {
            Log.d(TAG, "跳过去重窗口内的重复 VPN 授权提醒通知")
            return false
        }
        return postAlertNotification(
            context = context,
            notificationId = PERMISSION_NOTIFICATION_ID,
            requestCode = PERMISSION_PENDING_INTENT_REQUEST_CODE,
            title = title,
            message = message,
            openLogsOnFailure = false,
            includeLogsAction = false,
            onLogWarn = onLogWarn,
        )
    }

    fun postFailureAlert(
        context: Context,
        title: String,
        message: String,
        onLogWarn: (String) -> Unit = { Log.w(TAG, it) },
    ): Boolean {
        if (!BackgroundPermission.areNotificationsEnabled(context)) {
            onLogWarn("无法发送 VPN 失败告警通知：通知权限未授予或系统通知已关闭")
            return false
        }
        return postAlertNotification(
            context = context,
            notificationId = FAILURE_NOTIFICATION_ID,
            requestCode = FAILURE_PENDING_INTENT_REQUEST_CODE,
            title = title,
            message = message,
            openLogsOnFailure = true,
            includeLogsAction = true,
            onLogWarn = onLogWarn,
        )
    }

    private fun postAlertNotification(
        context: Context,
        notificationId: Int,
        requestCode: Int,
        title: String,
        message: String,
        openLogsOnFailure: Boolean,
        includeLogsAction: Boolean,
        onLogWarn: (String) -> Unit,
    ): Boolean =
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                manager.getNotificationChannel(CHANNEL_ALERT_ID) == null
            ) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ALERT_ID,
                        context.getString(R.string.vpn_alert_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = context.getString(R.string.vpn_alert_channel_desc)
                    },
                )
            }
            val contentIntent =
                PendingIntent.getActivity(
                    context,
                    requestCode,
                    VpnGrantTrampolineActivity.createIntent(
                        context = context,
                        openLogsOnFailure = openLogsOnFailure,
                    ),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val builder =
                NotificationCompat
                    .Builder(context, CHANNEL_ALERT_ID)
                    .setSmallIcon(R.drawable.ic_stat_vpn)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(contentIntent)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            if (includeLogsAction) {
                val logsIntent =
                    PendingIntent.getActivity(
                        context,
                        FAILURE_LOGS_ACTION_REQUEST_CODE,
                        MainActivity.createDiagnosticLogsIntent(context),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                builder.addAction(
                    0,
                    context.getString(R.string.vpn_alert_action_logs),
                    logsIntent,
                )
            }
            manager.notify(notificationId, builder.build())
            true
        }.onFailure { err ->
            onLogWarn("发送 VPN 告警通知失败: ${err.message}")
        }.getOrDefault(false)

    private fun currentElapsedRealtimeMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
}
