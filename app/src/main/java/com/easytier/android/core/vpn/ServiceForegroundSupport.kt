package com.easytier.android.core.vpn

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.util.runIgnoringExceptions

/**
 * 安全切入前台：兼容 Android 14+ specialUse 类型声明，并兜底捕获 Android 15/16
 * 从开机广播或受限后台启动时可能抛出的 ForegroundServiceStartNotAllowedException，
 * 降级为普通通知保活而不触发主线程崩溃。
 */
internal fun Service.safeStartForeground(
    gate: ForegroundStartGate,
    notificationId: Int,
    notification: Notification,
    logTag: String,
): Boolean {
    gate.markStartForegroundCalled()
    return runCatching {
        ServiceCompat.startForeground(
            this,
            notificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        true
    }.onFailure { err ->
        val msg = "startForeground 受限降级为普通状态通知: ${err.message}"
        Log.w(logTag, msg)
        runIgnoringExceptions {
            EasyTierApp
                .get()
                .container.diagnosticLogStore
                .w(logTag, msg)
        }
        runIgnoringExceptions {
            getSystemService(NotificationManager::class.java)
                ?.notify(notificationId, notification)
        }
    }.getOrDefault(false)
}

internal fun Context.postNotificationInPlace(
    notificationId: Int,
    notification: Notification,
    logTag: String,
): Boolean {
    val manager = getSystemService(NotificationManager::class.java) ?: return false
    return runCatching {
        manager.notify(notificationId, notification)
        true
    }.onFailure { err ->
        Log.w(logTag, "原地刷新前台通知失败: ${err.message}")
    }.getOrDefault(false)
}

internal fun Context.createNotificationChannel(
    channelId: String,
    @StringRes nameRes: Int,
    @StringRes descriptionRes: Int,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel =
            NotificationChannel(
                channelId,
                getString(nameRes),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(descriptionRes)
                setShowBadge(false)
            }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }
}

internal interface PendingIntentCreator {
    fun getActivity(
        context: Context,
        requestCode: Int,
        intent: Intent,
        flags: Int,
    ): PendingIntent

    fun getService(
        context: Context,
        requestCode: Int,
        intent: Intent,
        flags: Int,
    ): PendingIntent

    object Default : PendingIntentCreator {
        override fun getActivity(
            context: Context,
            requestCode: Int,
            intent: Intent,
            flags: Int,
        ): PendingIntent = PendingIntent.getActivity(context, requestCode, intent, flags)

        override fun getService(
            context: Context,
            requestCode: Int,
            intent: Intent,
            flags: Int,
        ): PendingIntent = PendingIntent.getService(context, requestCode, intent, flags)
    }
}

internal class OngoingNotificationPendingIntents(
    val contentIntent: PendingIntent,
    val stopIntent: PendingIntent,
    val reconnectIntent: PendingIntent? = null,
) {
    companion object {
        private const val REQUEST_CODE_CONTENT = 0
        private const val REQUEST_CODE_STOP = 1
        private const val REQUEST_CODE_RECONNECT = 2
        private const val PENDING_INTENT_FLAGS =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        @Volatile
        internal var creator: PendingIntentCreator = PendingIntentCreator.Default

        fun create(
            context: Context,
            stopActionIntent: Intent,
            reconnectActionIntent: Intent? = null,
        ): OngoingNotificationPendingIntents {
            val activeCreator = creator
            return OngoingNotificationPendingIntents(
                contentIntent =
                    activeCreator.getActivity(
                        context = context,
                        requestCode = REQUEST_CODE_CONTENT,
                        intent = Intent(context, MainActivity::class.java),
                        flags = PENDING_INTENT_FLAGS,
                    ),
                stopIntent =
                    activeCreator.getService(
                        context = context,
                        requestCode = REQUEST_CODE_STOP,
                        intent = stopActionIntent,
                        flags = PENDING_INTENT_FLAGS,
                    ),
                reconnectIntent =
                    reconnectActionIntent?.let { reconnectIntent ->
                        activeCreator.getService(
                            context = context,
                            requestCode = REQUEST_CODE_RECONNECT,
                            intent = reconnectIntent,
                            flags = PENDING_INTENT_FLAGS,
                        )
                    },
            )
        }
    }
}

internal fun Context.buildOngoingNotification(
    channelId: String,
    text: String,
    pendingIntents: OngoingNotificationPendingIntents,
    priority: Int? = null,
    sessionStartWallClockMs: Long? = null,
    includeReconnectAction: Boolean = pendingIntents.reconnectIntent != null,
): Notification {
    val builder =
        NotificationCompat
            .Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pendingIntents.contentIntent)
            .setOngoing(true)
            .setSilent(true)
    if (sessionStartWallClockMs != null && sessionStartWallClockMs > 0L) {
        builder
            .setWhen(sessionStartWallClockMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
    }
    if (includeReconnectAction && pendingIntents.reconnectIntent != null) {
        builder.addAction(0, getString(R.string.vpn_action_reconnect), pendingIntents.reconnectIntent)
    }
    builder.addAction(0, getString(R.string.vpn_action_stop), pendingIntents.stopIntent)
    if (priority != null) {
        builder.setPriority(priority)
    }
    return builder.build()
}

internal fun Context.buildOngoingNotification(
    channelId: String,
    text: String,
    stopActionIntent: Intent,
    priority: Int? = null,
    sessionStartWallClockMs: Long? = null,
    reconnectActionIntent: Intent? = null,
): Notification =
    buildOngoingNotification(
        channelId = channelId,
        text = text,
        pendingIntents =
            OngoingNotificationPendingIntents.create(
                context = this,
                stopActionIntent = stopActionIntent,
                reconnectActionIntent = reconnectActionIntent,
            ),
        priority = priority,
        sessionStartWallClockMs = sessionStartWallClockMs,
        includeReconnectAction = reconnectActionIntent != null,
    )

/** 外部停止（通知栏「停止」/ VPN 被撤销 / TUN 建立失败）：重置服务开关并停全部核心实例。 */
internal fun stopAllExternally(logTag: String) {
    runCatching {
        EasyTierApp
            .get()
            .container.vpnController
            .onStoppedExternally()
    }.onFailure { Log.w(logTag, "获取容器失败，跳过停止核心实例", it) }
}

internal fun Context.scheduleTaskRecovery(
    serviceClass: Class<out Service>,
    recoverAction: String,
    requestCode: Int,
    logTag: String,
    delayMs: Long = 5_000L,
) {
    val shouldRecover =
        runCatching {
            EasyTierApp
                .get()
                .container.vpnController
                .shouldAutoRecover()
        }.getOrDefault(false)
    if (!shouldRecover) return
    val appContext = applicationContext
    scheduleServiceRecoveryAlarm(
        context = appContext,
        intent = Intent(appContext, serviceClass).setAction(recoverAction),
        requestCode = requestCode,
        logTag = logTag,
        delayMs = delayMs,
    )
}

internal fun scheduleServiceRecoveryAlarm(
    context: Context,
    intent: Intent,
    requestCode: Int,
    logTag: String,
    delayMs: Long = 5_000L,
) {
    runCatching {
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(context, requestCode, intent, flags)
            } else {
                PendingIntent.getService(context, requestCode, intent, flags)
            }
        alarm.set(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + delayMs,
            pending,
        )
    }.onFailure { Log.w(logTag, "调度任务移除恢复闹钟失败: ${it.message}") }
}
